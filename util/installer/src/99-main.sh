gt_install_core() {
  local key value resume=no before after file state_dir status=0 confirmation=install-core
  [[ "$MODE" != --bootstrap ]] || confirmation=install
  local completed_status
  completed_status=0
  gt_completed || completed_status=$?
  (( completed_status == 3 )) || return "$completed_status"
  gt_require_supported_platform || return $?
  state_dir=$(gt_path /var/lib/gt-install)
  gt_question_model
  if [[ -e "$state_dir/state" || -L "$state_dir/state" ]]; then
    if ! gt_state_load || ! gt_secrets_load; then
      gt_core_error 'Invalid journal or missing/invalid original secrets; recover them before resuming.'; return 2
    fi
    resume=yes
    [[ "$MODE" == --bootstrap || -z "${STATE[step.app]:-}" ]] ||
      { gt_core_error 'Application stage has begun; resume without a mode or with --install-app.'; return 2; }
  fi
  gt_inventory; gt_compatibility; gt_show_report || return $?
  if [[ "$resume" == no && "${FACT[host.class]}" != fresh ]]; then gt_core_error 'Host is not fresh.'; return 2; fi
  if [[ -n "$ANSWERS_FILE" ]]; then gt_answers_file "$ANSWERS_FILE" || return 2; fi
  if [[ "$CORE_CONFIRM" != yes || "$resume" == no && -z "$ANSWERS_FILE" ]]; then
    { exec {QUESTION_FD}<>/dev/tty; } 2>/dev/null ||
      { gt_core_error 'Terminal required, or use --answers FILE --yes.'; return 2; }
    QUESTION_OUTPUT=$QUESTION_FD
  fi
  if [[ "$resume" == no ]]; then
    gt_prepare_root || return $?
    if [[ -n "$ANSWERS_FILE" ]]; then
      gt_file_questions || return 2
      gt_prepare_secrets || return $?
    else gt_interactive_answers || return $?; fi
  else
    # Configuration and application secrets are immutable in this core stage. Never rotate them.
    for key in "${!FILE_ANSWERS[@]}"; do
      [[ "$key" != DB_ROOT_PASSWORD ]] || continue
      if [[ "${Q_TYPE[$key]}" == secret ]]; then value=${SECRET[$key]:-}; else value=${ANSWER[$key]:-}; fi
      [[ "${FILE_ANSWERS[$key]}" == "$value" ]] || { gt_answers_error differs "$key"; return 2; }
    done
    if [[ "$MODE" != --bootstrap || "${STATE[step.core]:-}" != complete ]]; then
      if [[ "${STATE[new_database_server]}" == yes || "${FACT[database.query]}" != ok ]]; then
        gt_collect_secret DB_ROOT_PASSWORD no no || return $?
      fi
      if [[ "${FACT[database.vendor]}" != absent ]]; then
        file=$(gt_db_options DB_ROOT_PASSWORD root) || return 2
        gt_database "$file"; rm -f -- "$file"
        gt_compatibility
      fi
    fi
  fi
  if ! gt_execution_plan; then gt_show_plan; return 2; fi
  if [[ "$MODE" != --bootstrap ]]; then gt_prepare_dns || return $?; fi
  gt_execution_plan; local plan_status=$?
  # A blocked plan is shown on its own; an executable one is shown together with the Install question.
  if (( plan_status != 0 )) || [[ "$FRONTEND" != whiptail ]]; then gt_show_plan
  else gt_plan_report > "$SCRATCH/plan.txt"; fi
  (( plan_status == 0 )) || return 2
  before=$(gt_install_snapshot | LC_ALL=C sort | sha256sum)
  if [[ "$CORE_CONFIRM" != yes ]]; then
    gt_confirm "$confirmation" || return 130
    [[ "$FRONTEND" != whiptail ]] || cat -- "$SCRATCH/plan.txt" >> "$TRANSCRIPT"
  fi
  gt_gauge_start || return 2
  gt_inventory
  if [[ "${FACT[database.vendor]}" != absent && -n "${SECRET[DB_ROOT_PASSWORD]:-}" ]]; then
    file=$(gt_db_options DB_ROOT_PASSWORD root) || return 2; gt_database "$file"; rm -f -- "$file"
  fi
  gt_compatibility
  if [[ "$MODE" != --bootstrap ]]; then gt_verify_dns || return 2; fi
  if ! gt_execution_plan; then gt_plan_report; return 2; fi
  after=$(gt_install_snapshot | LC_ALL=C sort | sha256sum)
  [[ "$before" == "$after" ]] ||
    { gt_core_error 'Inventory changed after planning; run again to review a fresh plan.'; return 2; }
  gt_private_dir "$state_dir" || return 2
  gt_no_symlinks "$state_dir/lock" || return 2
  if [[ -z "$LOCK_FD" ]]; then exec {LOCK_FD}>"$state_dir/lock" || return 2; fi
  flock -n "$LOCK_FD" || { gt_message lock >&2; return 2; }
  if [[ "$resume" == no ]]; then gt_core_begin || return 2; fi
  if [[ "$MODE" == --bootstrap ]]; then
    STATE[scope]=bootstrap STATE[resource.bootstrap_plan]=${before%% *}
    gt_state_save || return 2
    BOOTSTRAP_APPROVED=yes BOOTSTRAP_WEB=${FACT[bootstrap.web]}
  fi
  if [[ "$MODE" != --bootstrap || "${STATE[step.core]:-}" != complete ]]; then
    gt_build_record || return 2
    gt_core_execute || status=$?
    (( status == 10 )) || return "$status"
  fi
  if [[ "$MODE" == --bootstrap ]]; then gt_bootstrap_execute; else return 10; fi
}

gt_cleanup() {
  set +vx
  gt_restore_terminal
  gt_gauge_stop
  gt_transcript_print
  if [[ "${STATE[step.toolchains]:-}" == running ]]; then gt_alternatives_restore || :; fi
  SECRET=() SECRET_STATUS=() FILE_ANSWERS=() SECRET_INPUT=''
  PRIVATE_CONTENT=''
  local dir
  for dir in "${PRIVATE_FILES[@]}"; do rm -f -- "$dir"; done
  for dir in "${PRIVATE_DIRS[@]}"; do rm -rf -- "$dir"; done
  [[ -z "$SCRATCH" ]] || rm -rf -- "$SCRATCH"
}
main() {
  set +vx
  gt_reset
  local arg
  while (( $# )); do
    arg=$1; shift
    case "$arg" in
      --check|--dry-run|--list-keys|--prepare|--install-core|--install-app|--install-web|--check-mail|--uninstall)
        [[ -z "$MODE" || "$MODE" == "$arg" ]] || { gt_message mode >&2; return 2; }
        MODE=$arg ;;
      --answers)
        [[ $# -gt 0 && -z "$ANSWERS_FILE" && -n "$1" && "$1" != --* ]] || { gt_message mode >&2; return 2; }
        ANSWERS_FILE=$1; shift ;;
      --plain) PLAIN_FORCED=yes ;;
      --yes) CORE_CONFIRM=yes ;;
      --remove-database) UNINSTALL_DATABASE=yes ;;
      --remove-packages) UNINSTALL_PACKAGES=yes ;;
      --help|-h)
        # The Debian package installs this bundle as /usr/sbin/gt-install; a downloaded copy runs through bash.
        if [[ "${BASH_SOURCE[0]:-}" == /usr/sbin/gt-install ]]; then printf 'Usage: sudo gt-install'
        else printf 'Usage: sudo bash gt-install.sh'; fi
        cat <<'USAGE'
 [--answers FILE] [--yes] [--plain]
Without a mode: review and confirm the full bootstrap, or resume its journal.
Questions use whiptail dialogs in a terminal of at least 80x24; --plain asks them as single lines.
Optional stages (all accept --plain):
  --check | --dry-run                     read-only inventory and plan; no answers file
  --list-keys [--answers FILE]            keys an answers file needs on this fresh host; no terminal
  --prepare [--answers FILE]
  --install-core [--answers FILE] [--yes]
  --install-app [--yes] | --install-web [--yes]
  --check-mail [--answers FILE] [--yes]   FILE may change the SMTP answers until mail is verified
  --uninstall [--remove-database] [--remove-packages] [--answers FILE] [--yes]
                                          remove the installation; database and packages stay unless named
USAGE
        return 0 ;;
      *) gt_message mode >&2; return 2 ;;
    esac
  done
  [[ -n "$MODE" ]] || MODE=--bootstrap
  [[ ( -z "$ANSWERS_FILE" || "$MODE" == --bootstrap || "$MODE" == --list-keys || "$MODE" == --prepare ||
      "$MODE" == --install-core || "$MODE" == --check-mail || "$MODE" == --uninstall ) &&
    ( "$CORE_CONFIRM" == no || "$MODE" == --bootstrap || "$MODE" == --install-core || "$MODE" == --install-app ||
      "$MODE" == --install-web || "$MODE" == --check-mail || "$MODE" == --uninstall ) &&
    ( "$UNINSTALL_DATABASE$UNINSTALL_PACKAGES" == nono || "$MODE" == --uninstall ) ]] ||
    { gt_message mode >&2; return 2; }
  [[ -n "${BASH_SOURCE[0]:-}" && -f "${BASH_SOURCE[0]}" ]] || { gt_message pipe >&2; return 2; }
  (( EUID == 0 )) || { gt_message root >&2; return 2; }
  command -v timeout >/dev/null || { gt_message unavailable timeout >&2; return 1; }
  # Read an existing lock without creating the state directory or lock file.
  if [[ -e /var/lib/gt-install/lock ]]; then
    if ! exec {LOCK_FD}</var/lib/gt-install/lock || ! flock -n "$LOCK_FD"; then gt_message lock >&2; return 2; fi
  fi
  umask 077
  SCRATCH=$(mktemp -d) || return 1
  TRANSCRIPT="$SCRATCH/transcript"
  trap gt_cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  export GIT_TERMINAL_PROMPT=0
  gt_frontend_select
  local status=0
  # A started uninstall owns the host until it finishes; every other mode would act on half-removed resources.
  if [[ "$MODE" != --uninstall && -e /var/lib/gt-install/uninstall ]]; then
    gt_text 'An uninstall is in progress; resume it with --uninstall.' \
      'Eine Deinstallation ist im Gang; mit --uninstall fortsetzen.' >&2
    gt_frontend_finish
    return 2
  fi
  case "$MODE" in
    --dry-run) gt_dry_run || status=$? ;;
    --list-keys) gt_list_keys || status=$? ;;
    --prepare) gt_prepare || status=$? ;;
    --bootstrap|--install-core) gt_install_core || status=$? ;;
    --install-app) gt_install_app || status=$? ;;
    --install-web) gt_install_web || status=$? ;;
    --check-mail) gt_check_mail || status=$? ;;
    --uninstall) gt_uninstall || status=$? ;;
    *) gt_check || status=$? ;;
  esac
  gt_frontend_finish
  return "$status"
}

[[ "${GT_INSTALL_SOURCE_ONLY:-}" == 1 ]] || main "$@"
