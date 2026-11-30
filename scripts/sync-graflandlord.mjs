#!/usr/bin/env node
/**
 * One-way synchronizer of the reusable Grafiosch libraries from `grafioschtrader` (master) into a
 * sibling `graflandlord` checkout (consumer).
 *
 * Why a script instead of symlinks / git submodules:
 *   `grafioschtrader` evolves continuously (Java, Spring Boot, Angular, Optimus UI, DB baseline),
 *   whereas `graflandlord` upgrades between stable checkpoints on its own schedule. Copying only
 *   on demand keeps `graflandlord` buildable while `grafioschtrader` is mid-refactoring, and
 *   syncing code + POM versions + `V0_10_0__init.sql` together prevents the schema baseline from
 *   drifting ahead of the Java/TypeScript library code.
 *
 * Scopes (`--only=backend,frontend,baseline,style`; default: all four):
 *   backend   Mirrors `backend/grafiosch-base`, `backend/grafiosch-server-base` (and
 *             `backend/grafiosch-test-integration` if present in target unless
 *             `--skip-test-integration`), sets `<relativePath/>` on their `grafioschtrader`
 *             `<parent>` block so Maven resolves it from `~/.m2` without reactor warnings, and
 *             aligns the `grafiosch-*` dependency versions in `graflandlord-common/pom.xml`,
 *             `graflandlord-server/pom.xml` and `backend/pom.xml`.
 *   frontend  Mirrors `frontend/src/app/lib` and copies `frontend/src/moment-locales.d.ts` and
 *             `frontend/scripts/fix-optimus-menubar-tracking.mjs`.
 *   baseline  Copies `backend/grafiosch-test-integration/migration-baseline/V0_10_0__init.sql` to
 *             `backend/graflandlord-server/src/main/resources/db/migration/V0_10_0__init.sql`
 *             (refresh it from the live master DB via `backend/g.bat` first when entities changed).
 *   style     Mirrors `gt-code-style` (Spotless formatter input referenced by `${gt.java.formatter}`)
 *             and copies `.editorconfig` and `frontend/.prettierrc.json`.
 *
 * Safety guards (bypass with `--force`; `--dry-run` always runs read-only):
 *   1. Refuses to write if `<target>/.git` does not exist yet.
 *   2. Refuses to overwrite uncommitted edits inside the mirrored paths of `<target>` so accidental
 *      local fixes in `graflandlord`'s copy of `grafiosch-*` or `src/app/lib` are not lost.
 *   3. Preserves IDE and build metadata in `<target>` (`target/`, `.settings/`, `.project`,
 *      `.classpath`, `.idea/`, `*.launch`, etc.) while removing obsolete tracked library files.
 *
 * Usage:
 *   node scripts/sync-graflandlord.mjs --dry-run
 *   node scripts/sync-graflandlord.mjs [--target=../graflandlord]
 *   node scripts/sync-graflandlord.mjs --only=backend,baseline,style
 *   node scripts/sync-graflandlord.mjs --only=frontend,style
 */

import { spawnSync } from 'node:child_process';
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync
} from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import process from 'node:process';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DEFAULT_TARGET = process.env.GRAFLANDLORD_DIR
  ? path.resolve(process.env.GRAFLANDLORD_DIR)
  : path.resolve(REPO_ROOT, '..', 'graflandlord');

const ALL_SCOPES = ['backend', 'frontend', 'baseline', 'style'];

const BASELINE_REL_SRC = 'backend/grafiosch-test-integration/migration-baseline/V0_10_0__init.sql';
const BASELINE_REL_DST = 'backend/graflandlord-server/src/main/resources/db/migration/V0_10_0__init.sql';

/** Local build outputs and IDE metadata inside a module that must never be copied or deleted. */
const PRESERVED_DIR_NAMES = new Set([
  'target',
  'bin',
  'out',
  'dist',
  'node_modules',
  '.settings',
  '.apt_generated',
  '.sts4-cache',
  '.externalToolBuilders',
  '.sonarlint',
  '.recommenders',
  '.rewrite-cache',
  '.idea',
  '.vscode',
  '.git'
]);

function isPreservedFileName(name) {
  return (
    name === '.project' ||
    name === '.classpath' ||
    name === '.factorypath' ||
    name === '.springBeans' ||
    name === '.loadpath' ||
    name === '.DS_Store' ||
    name === 'Thumbs.db' ||
    name.endsWith('.launch') ||
    name.endsWith('.iml') ||
    name.endsWith('.versionsBackup')
  );
}

function fail(msg) {
  console.error(`sync-graflandlord: ${msg}`);
  process.exit(1);
}

function toPosix(p) {
  return p.split(path.sep).join('/');
}

function parseArgs() {
  const opts = {
    target: DEFAULT_TARGET,
    dryRun: false,
    force: false,
    verbose: false,
    skipBaseline: false,
    skipTestIntegration: false,
    scopes: new Set(ALL_SCOPES)
  };

  for (const raw of process.argv.slice(2)) {
    if (raw === '--help' || raw === '-h') {
      printHelp();
      process.exit(0);
    } else if (raw === '--dry-run' || raw === '-n') {
      opts.dryRun = true;
    } else if (raw === '--force') {
      opts.force = true;
    } else if (raw === '--verbose' || raw === '-v') {
      opts.verbose = true;
    } else if (raw === '--skip-baseline') {
      opts.skipBaseline = true;
    } else if (raw === '--skip-test-integration') {
      opts.skipTestIntegration = true;
    } else if (raw.startsWith('--target=')) {
      opts.target = path.resolve(raw.slice('--target='.length));
    } else if (raw.startsWith('--only=')) {
      const requested = raw
        .slice('--only='.length)
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      if (requested.length === 0) {
        fail('--only=... requires at least one scope (backend,frontend,baseline,style)');
      }
      for (const s of requested) {
        if (!ALL_SCOPES.includes(s)) {
          fail(`Unknown scope '${s}' in --only=... (expected subset of ${ALL_SCOPES.join(', ')})`);
        }
      }
      opts.scopes = new Set(requested);
    } else {
      fail(`Unrecognized argument: ${raw} (pass --help for usage)`);
    }
  }

  if (opts.skipBaseline) {
    opts.scopes.delete('baseline');
  }
  return opts;
}

function printHelp() {
  console.log(`Usage: node scripts/sync-graflandlord.mjs [options]

Synchronizes shared Grafiosch modules, code-style definitions and the portable DB baseline from
grafioschtrader into graflandlord.

Options:
  --target=<path>           Path to graflandlord root (default: $GRAFLANDLORD_DIR or ../graflandlord)
  --dry-run, -n             Preview additions, updates, deletions and drift notes without writing
  --only=<scopes>           Comma-separated subset of: ${ALL_SCOPES.join(', ')}
  --skip-baseline           Do not copy V0_10_0__init.sql
  --skip-test-integration   Do not sync backend/grafiosch-test-integration
  --force                   Allow writing without <target>/.git or over uncommitted mirrored edits
  --verbose, -v             Print every individual added, updated and deleted file path
  --help, -h                Show this help text`);
}

// ---------------------------------------------------------------------------
// Source file discovery & target clean-walk
// ---------------------------------------------------------------------------

/**
 * Lists non-ignored files inside `relDir` of `grafioschtrader` as POSIX paths relative to `relDir`.
 * Uses `git ls-files --cached --others --exclude-standard` so `.gitignore` rules exclude `target/`,
 * `.settings/`, `.classpath`, `node_modules/`, etc., while new uncommitted library files are included.
 */
function collectSourceFiles(relDir) {
  const absDir = path.join(REPO_ROOT, relDir);
  if (!existsSync(absDir)) {
    fail(`Source directory missing in grafioschtrader: ${relDir}`);
  }
  const prefix = `${toPosix(relDir)}/`;
  const git = spawnSync(
    'git',
    ['-C', REPO_ROOT, 'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', toPosix(relDir)],
    { maxBuffer: 64 * 1024 * 1024 }
  );
  if (!git.error && git.status === 0) {
    return git.stdout
      .toString('utf8')
      .split('\0')
      .filter((entry) => entry.startsWith(prefix))
      .filter((entry) => existsSync(path.join(REPO_ROOT, entry)))
      .map((entry) => entry.slice(prefix.length))
      .sort();
  }
  return walkNonPreservedFiles(absDir);
}

/** Lists non-preserved files under `rootDir` as sorted POSIX paths relative to `rootDir`. */
function walkNonPreservedFiles(rootDir) {
  if (!existsSync(rootDir)) {
    return [];
  }
  const collected = [];
  const visit = (currentDir, relPrefix) => {
    for (const entry of readdirSync(currentDir, { withFileTypes: true })) {
      if (entry.isDirectory()) {
        if (!PRESERVED_DIR_NAMES.has(entry.name)) {
          visit(path.join(currentDir, entry.name), relPrefix ? `${relPrefix}/${entry.name}` : entry.name);
        }
      } else if (entry.isFile() && !isPreservedFileName(entry.name)) {
        collected.push(relPrefix ? `${relPrefix}/${entry.name}` : entry.name);
      }
    }
  };
  visit(rootDir, '');
  return collected.sort();
}

/** Removes empty non-preserved subdirectories inside `rootDir` bottom-up after file deletions. */
function pruneEmptyDirectories(rootDir) {
  if (!existsSync(rootDir)) {
    return;
  }
  const visit = (currentDir, isRoot) => {
    for (const entry of readdirSync(currentDir, { withFileTypes: true })) {
      if (entry.isDirectory() && !PRESERVED_DIR_NAMES.has(entry.name)) {
        visit(path.join(currentDir, entry.name), false);
      }
    }
    if (!isRoot && readdirSync(currentDir).length === 0) {
      rmSync(currentDir, { recursive: true });
    }
  };
  visit(rootDir, true);
}

// ---------------------------------------------------------------------------
// POM helpers
// ---------------------------------------------------------------------------

function readRootPomVersion(pomPath) {
  const xml = readFileSync(pomPath, 'utf8');
  const withoutParent = xml.replace(/<parent>[\s\S]*?<\/parent>/, '');
  const m = /<version>\s*([^<\s]+)\s*<\/version>/.exec(withoutParent);
  if (!m) {
    fail(`Cannot determine <version> from ${pomPath}`);
  }
  return m[1];
}

function readSpringBootParentVersion(pomPath) {
  const xml = readFileSync(pomPath, 'utf8');
  const parentMatch = /<parent>([\s\S]*?)<\/parent>/.exec(xml);
  if (!parentMatch || !/<artifactId>\s*spring-boot-starter-parent\s*<\/artifactId>/.test(parentMatch[1])) {
    return null;
  }
  return /<version>\s*([^<\s]+)\s*<\/version>/.exec(parentMatch[1])?.[1] ?? null;
}

function readPomProperty(pomPath, tagName) {
  const xml = readFileSync(pomPath, 'utf8');
  const re = new RegExp(`<${tagName.replace('.', '\\.')}>\\s*([^<\\s]+)\\s*<\\/${tagName.replace('.', '\\.')}>`);
  return re.exec(xml)?.[1] ?? null;
}

/**
 * Ensures `<relativePath/>` on a `<parent>` referencing `grafioschtrader:grafioschtrader`.
 * Inside `graflandlord/backend/<module>`, `../pom.xml` is `graflandlord:graflandlord`, so omitting
 * `<relativePath/>` or keeping `../pom.xml` triggers Maven parent-mismatch warnings/errors instead
 * of looking up the `grafioschtrader` parent POM cleanly from `~/.m2`.
 */
function ensureEmptyParentRelativePath(pomXml) {
  return pomXml.replace(/<parent>([\s\S]*?)<\/parent>/, (full, inner) => {
    if (!/<groupId>\s*grafioschtrader\s*<\/groupId>/.test(inner)) {
      return full;
    }
    if (/<relativePath\s*\/>/.test(inner)) {
      return full;
    }
    if (/<relativePath>[\s\S]*?<\/relativePath>/.test(inner)) {
      return `<parent>${inner.replace(/<relativePath>[\s\S]*?<\/relativePath>/, '<relativePath/>')}</parent>`;
    }
    const indentMatch = /^(\s*)<version>/m.exec(inner);
    const indent = indentMatch ? indentMatch[1] : '    ';
    const eol = pomXml.includes('\r\n') ? '\r\n' : '\n';
    return `<parent>${inner.replace(/(<\/version>)/, `$1${eol}${indent}<relativePath/>`)}</parent>`;
  });
}

/**
 * Updates literal `<version>` tags of `grafioschtrader:grafiosch-base` and `grafiosch-server-base`
 * dependencies (plus `<grafiosch.version>` if defined) in a consumer POM to `gtVersion`.
 */
function updateGrafioschDependencyVersions(pomXml, gtVersion) {
  let count = 0;
  let updated = pomXml.replace(/<dependency>([\s\S]*?)<\/dependency>/g, (full, inner) => {
    if (
      !/<groupId>\s*grafioschtrader\s*<\/groupId>/.test(inner) ||
      !/<artifactId>\s*grafiosch(?:-server)?-base\s*<\/artifactId>/.test(inner)
    ) {
      return full;
    }
    return `<dependency>${inner.replace(/<version>\s*([^$\s<][^<]*?)\s*<\/version>/, (vFull, oldVer) => {
      if (oldVer.trim() === gtVersion) {
        return vFull;
      }
      count++;
      return `<version>${gtVersion}</version>`;
    })}</dependency>`;
  });

  updated = updated.replace(/<grafiosch\.version>\s*([^<]*?)\s*<\/grafiosch\.version>/g, (vFull, oldVer) => {
    if (oldVer.trim() === gtVersion) {
      return vFull;
    }
    count++;
    return `<grafiosch.version>${gtVersion}</grafiosch.version>`;
  });

  return { updated, count };
}

// ---------------------------------------------------------------------------
// Sync primitives
// ---------------------------------------------------------------------------

function mirrorDirectory(relDir, targetRoot, opts, transformContent = null) {
  const srcRoot = path.join(REPO_ROOT, relDir);
  const dstRoot = path.join(targetRoot, relDir);
  const srcFiles = collectSourceFiles(relDir);
  const srcSet = new Set(srcFiles);
  const existingDstFiles = walkNonPreservedFiles(dstRoot);

  const added = [];
  const updated = [];
  const deleted = [];
  let unchanged = 0;

  for (const relFile of srcFiles) {
    const srcPath = path.join(srcRoot, relFile);
    const dstPath = path.join(dstRoot, relFile);
    let srcBuf = readFileSync(srcPath);
    if (transformContent) {
      srcBuf = transformContent(relFile, srcBuf);
    }

    if (!existsSync(dstPath)) {
      added.push(relFile);
      if (!opts.dryRun) {
        mkdirSync(path.dirname(dstPath), { recursive: true });
        writeFileSync(dstPath, srcBuf);
      }
    } else {
      const dstBuf = readFileSync(dstPath);
      if (Buffer.compare(srcBuf, dstBuf) === 0) {
        unchanged++;
      } else {
        updated.push(relFile);
        if (!opts.dryRun) {
          writeFileSync(dstPath, srcBuf);
        }
      }
    }
  }

  for (const relFile of existingDstFiles) {
    if (!srcSet.has(relFile)) {
      deleted.push(relFile);
      if (!opts.dryRun) {
        rmSync(path.join(dstRoot, relFile));
      }
    }
  }

  if (!opts.dryRun && deleted.length > 0) {
    pruneEmptyDirectories(dstRoot);
  }

  reportUnit(relDir, { added, updated, deleted, unchanged }, opts);
  return { added: added.length, updated: updated.length, deleted: deleted.length, unchanged };
}

function syncSingleFile(relSrc, relDst, targetRoot, opts) {
  const srcPath = path.join(REPO_ROOT, relSrc);
  const dstPath = path.join(targetRoot, relDst);
  if (!existsSync(srcPath)) {
    fail(`Source file missing in grafioschtrader: ${relSrc}`);
  }
  const srcBuf = readFileSync(srcPath);
  const added = [];
  const updated = [];
  let unchanged = 0;

  if (!existsSync(dstPath)) {
    added.push(relDst);
    if (!opts.dryRun) {
      mkdirSync(path.dirname(dstPath), { recursive: true });
      copyFileSync(srcPath, dstPath);
    }
  } else if (Buffer.compare(srcBuf, readFileSync(dstPath)) === 0) {
    unchanged = 1;
  } else {
    updated.push(relDst);
    if (!opts.dryRun) {
      copyFileSync(srcPath, dstPath);
    }
  }

  reportUnit(relDst, { added, updated, deleted: [], unchanged }, opts);
}

function syncConsumerPomVersions(targetRoot, gtVersion, opts) {
  const candidateRelPoms = [
    'backend/pom.xml',
    'backend/graflandlord-common/pom.xml',
    'backend/graflandlord-server/pom.xml'
  ];
  for (const relPom of candidateRelPoms) {
    const pomPath = path.join(targetRoot, relPom);
    if (!existsSync(pomPath)) {
      continue;
    }
    const original = readFileSync(pomPath, 'utf8');
    const { updated, count } = updateGrafioschDependencyVersions(original, gtVersion);
    if (count > 0) {
      if (!opts.dryRun) {
        writeFileSync(pomPath, updated, 'utf8');
      }
      console.log(`  ~ ${relPom}: updated ${count} grafiosch-* version reference(s) -> ${gtVersion}`);
    } else if (opts.verbose) {
      console.log(`  = ${relPom}: grafiosch-* version references already at ${gtVersion} (or none)`);
    }
  }
}

function reportUnit(label, { added, updated, deleted, unchanged }, opts) {
  const changedCount = added.length + updated.length + deleted.length;
  const tag = changedCount === 0 ? '=' : '~';
  console.log(
    `  ${tag} ${label}: +${added.length} added, ~${updated.length} updated, ` +
      `-${deleted.length} deleted, =${unchanged} unchanged`
  );
  if (opts.verbose) {
    for (const f of added) {
      console.log(`      + ${f}`);
    }
    for (const f of updated) {
      console.log(`      ~ ${f}`);
    }
    for (const f of deleted) {
      console.log(`      - ${f}`);
    }
  } else if (deleted.length > 0 && deleted.length <= 15) {
    for (const f of deleted) {
      console.log(`      - ${f}`);
    }
  }
}

// ---------------------------------------------------------------------------
// Safety & compatibility diagnostics
// ---------------------------------------------------------------------------

function verifyTargetSafety(targetRoot, mirroredRelPaths, opts) {
  if (!existsSync(targetRoot)) {
    fail(`Target directory does not exist: ${targetRoot}`);
  }
  if (!existsSync(path.join(targetRoot, 'backend')) || !existsSync(path.join(targetRoot, 'frontend'))) {
    fail(`Target '${targetRoot}' does not look like a graflandlord root (missing backend/ or frontend/).`);
  }

  const hasGit = existsSync(path.join(targetRoot, '.git'));
  if (!hasGit) {
    if (opts.dryRun) {
      console.log(
        `  WARN  Target '${targetRoot}' has no .git repository yet — initialize git before running without --dry-run.`
      );
      return;
    }
    if (!opts.force) {
      fail(
        `Target '${targetRoot}' is not a git repository (.git missing).\n` +
          `  Initialize git and create a baseline commit first so synced changes can be reviewed or reverted:\n` +
          `    cd "${targetRoot}" && git init && git add -A && git commit -m "Initial snapshot before GT sync"\n` +
          `  Or pass --dry-run to preview, or --force to write without git.`
      );
    }
    return;
  }

  const existingMirrored = mirroredRelPaths.filter((p) => existsSync(path.join(targetRoot, p)));
  if (existingMirrored.length === 0) {
    return;
  }
  const status = spawnSync('git', ['-C', targetRoot, 'status', '--porcelain', '--', ...existingMirrored], {
    maxBuffer: 16 * 1024 * 1024
  });
  if (!status.error && status.status === 0) {
    const dirtyLines = status.stdout
      .toString('utf8')
      .split(/\r?\n/)
      .map((l) => l.trimEnd())
      .filter(Boolean);
    if (dirtyLines.length > 0) {
      const preview = dirtyLines.slice(0, 12).map((l) => `    ${l}`).join('\n');
      const more = dirtyLines.length > 12 ? `\n    ... (${dirtyLines.length - 12} more)` : '';
      if (opts.dryRun) {
        console.log(`  WARN  Target has uncommitted changes inside mirrored paths:\n${preview}${more}`);
      } else if (!opts.force) {
        fail(
          `Target has uncommitted changes inside mirrored paths:\n${preview}${more}\n` +
            `  Port shared changes to grafioschtrader first, commit/revert them in graflandlord, or pass --force.`
        );
      }
    }
  }
}

function runCompatibilityNotes(targetRoot, gtVersion, opts) {
  const notes = [];

  // 1. Local Maven repository (~/.m2) check for grafioschtrader parent & test-jar
  const m2Base = path.join(os.homedir(), '.m2', 'repository', 'grafioschtrader');
  const parentPomInM2 = path.join(m2Base, 'grafioschtrader', gtVersion, `grafioschtrader-${gtVersion}.pom`);
  const testJarInM2 = path.join(
    m2Base,
    'grafiosch-server-base',
    gtVersion,
    `grafiosch-server-base-${gtVersion}-tests.jar`
  );
  if (!existsSync(parentPomInM2) || !existsSync(testJarInM2)) {
    notes.push(
      `~/.m2 is missing grafioschtrader ${gtVersion} artifacts (parent POM or grafiosch-server-base test-jar) — ` +
        `run "cd backend && mvn clean install -DskipTests" in grafioschtrader.`
    );
  }

  // 2. Baseline freshness vs grafiosch-base entities
  if (opts.scopes.has('baseline')) {
    const baselinePath = path.join(REPO_ROOT, BASELINE_REL_SRC);
    const entitiesDir = path.join(REPO_ROOT, 'backend/grafiosch-base/src/main/java/grafiosch/entities');
    if (existsSync(baselinePath) && existsSync(entitiesDir)) {
      const baselineMtime = statSync(baselinePath).mtimeMs;
      const newerEntities = readdirSync(entitiesDir)
        .filter((f) => f.endsWith('.java'))
        .filter((f) => statSync(path.join(entitiesDir, f)).mtimeMs > baselineMtime);
      if (newerEntities.length > 0) {
        notes.push(
          `${BASELINE_REL_SRC} is older than ${newerEntities.length} entity file(s) in grafiosch-base ` +
            `(${newerEntities.slice(0, 4).join(', ')}${newerEntities.length > 4 ? ', ...' : ''}) — ` +
            `run backend\\g.bat first if the library schema changed.`
        );
      }
    }
  }

  // 3. Backend Java & Spring Boot version alignment
  const gtPom = path.join(REPO_ROOT, 'backend/pom.xml');
  const glPom = path.join(targetRoot, 'backend/pom.xml');
  if (existsSync(glPom)) {
    const gtJava = readPomProperty(gtPom, 'java.version');
    const glJava = readPomProperty(glPom, 'java.version');
    if (gtJava && glJava && gtJava !== glJava) {
      notes.push(`backend/pom.xml <java.version> is ${glJava} in graflandlord vs ${gtJava} in grafioschtrader.`);
    }
    const gtBoot = readSpringBootParentVersion(gtPom);
    const glBoot = readSpringBootParentVersion(glPom);
    if (gtBoot && glBoot && gtBoot !== glBoot) {
      notes.push(`spring-boot-starter-parent is ${glBoot} in graflandlord vs ${gtBoot} in grafioschtrader.`);
    }
  }

  // 4. Frontend Angular & Optimus UI alignment
  const gtPkgPath = path.join(REPO_ROOT, 'frontend/package.json');
  const glPkgPath = path.join(targetRoot, 'frontend/package.json');
  if (existsSync(gtPkgPath) && existsSync(glPkgPath)) {
    const gtPkg = JSON.parse(readFileSync(gtPkgPath, 'utf8'));
    const glPkg = JSON.parse(readFileSync(glPkgPath, 'utf8'));
    const gtNg = gtPkg.dependencies?.['@angular/core'];
    const glNg = glPkg.dependencies?.['@angular/core'];
    if (gtNg && glNg && gtNg !== glNg) {
      notes.push(`frontend/package.json @angular/core is '${glNg}' in graflandlord vs '${gtNg}' in grafioschtrader.`);
    }
    if (gtPkg.dependencies?.['@openng/optimus-ui'] && !glPkg.dependencies?.['@openng/optimus-ui']) {
      notes.push(
        `frontend/package.json in graflandlord does not declare '@openng/optimus-ui' yet ` +
          `(required by synced frontend/src/app/lib; see frontend/src/grafiosch-host/main.ts as reference).`
      );
    }
    if (!glPkg.scripts?.postinstall?.includes('fix-optimus-menubar-tracking.mjs')) {
      notes.push(
        `frontend/package.json in graflandlord has no "postinstall": "node scripts/fix-optimus-menubar-tracking.mjs".`
      );
    }
  }

  // 5. Port collision & Flyway baseline-on-migrate traps in graflandlord
  const glAppProps = path.join(targetRoot, 'backend/graflandlord-server/src/main/resources/application.properties');
  if (existsSync(glAppProps)) {
    const props = readFileSync(glAppProps, 'utf8');
    if (/^\s*server\.port\s*=\s*8081\b/m.test(props)) {
      notes.push(
        `graflandlord application.properties uses server.port=8081, which collides with grafiosch-test-integration ` +
          `(consider e.g. 8083 + frontend port 4204 so all stacks can run simultaneously).`
      );
    }
    if (/^\s*gt\.(jwt\.secret|main\.user\.admin\.mail|allowed\.users|demo\.account\.pattern)/m.test(props)) {
      notes.push(
        `graflandlord application.properties still sets legacy 'gt.*' library properties — rename them to 'g.*'.`
      );
    }
  }
  const glAppYaml = path.join(targetRoot, 'backend/graflandlord-server/src/main/resources/application.yaml');
  if (existsSync(glAppYaml)) {
    const yaml = readFileSync(glAppYaml, 'utf8');
    if (/baseline-on-migrate\s*:\s*true/.test(yaml)) {
      notes.push(
        `graflandlord application.yaml sets baseline-on-migrate: true — Flyway skips V0_10_0__init.sql on non-empty ` +
          `schemas (use baseline-on-migrate: false and validate-on-migrate: false; see migration-baseline/README.md).`
      );
    }
  }

  if (notes.length > 0) {
    console.log('\nCompatibility & follow-up notes:');
    for (const n of notes) {
      console.log(`  NOTE  ${n}`);
    }
  }
}

// ---------------------------------------------------------------------------

function shouldSyncTestIntegration(targetRoot, opts) {
  if (opts.skipTestIntegration) {
    return false;
  }
  if (existsSync(path.join(targetRoot, 'backend/grafiosch-test-integration'))) {
    return true;
  }
  const glBackendPom = path.join(targetRoot, 'backend/pom.xml');
  return (
    existsSync(glBackendPom) &&
    /<module>\s*grafiosch-test-integration\s*<\/module>/.test(readFileSync(glBackendPom, 'utf8'))
  );
}

function main() {
  const opts = parseArgs();
  const gtVersion = readRootPomVersion(path.join(REPO_ROOT, 'backend/pom.xml'));
  const includeTestIntegration = opts.scopes.has('backend') && shouldSyncTestIntegration(opts.target, opts);

  const mirroredPathsForDirtyCheck = [];
  if (opts.scopes.has('backend')) {
    mirroredPathsForDirtyCheck.push('backend/grafiosch-base', 'backend/grafiosch-server-base');
    if (includeTestIntegration) {
      mirroredPathsForDirtyCheck.push('backend/grafiosch-test-integration');
    }
  }
  if (opts.scopes.has('frontend')) {
    mirroredPathsForDirtyCheck.push(
      'frontend/src/app/lib',
      'frontend/src/moment-locales.d.ts',
      'frontend/src/test-setup.ts',
      'frontend/tsconfig.spec.json',
      'frontend/vitest.config.mts',
      'frontend/scripts/fix-optimus-menubar-tracking.mjs'
    );
  }
  if (opts.scopes.has('style')) {
    mirroredPathsForDirtyCheck.push('gt-code-style', '.editorconfig', 'frontend/.prettierrc.json');
  }
  if (opts.scopes.has('baseline')) {
    mirroredPathsForDirtyCheck.push(BASELINE_REL_DST);
  }

  const modeLabel = opts.dryRun ? 'DRY RUN (no files will be modified)' : 'APPLY';
  console.log(
    `Syncing grafioschtrader (${gtVersion}) -> ${opts.target}\n` +
      `Mode: ${modeLabel} | Scopes: ${[...opts.scopes].join(', ')}`
  );

  verifyTargetSafety(opts.target, mirroredPathsForDirtyCheck, opts);

  const pomTransform = (relFile, buf) =>
    relFile === 'pom.xml' ? Buffer.from(ensureEmptyParentRelativePath(buf.toString('utf8')), 'utf8') : buf;

  if (opts.scopes.has('backend')) {
    mirrorDirectory('backend/grafiosch-base', opts.target, opts, pomTransform);
    mirrorDirectory('backend/grafiosch-server-base', opts.target, opts, pomTransform);
    if (includeTestIntegration) {
      mirrorDirectory('backend/grafiosch-test-integration', opts.target, opts, pomTransform);
    }
    syncConsumerPomVersions(opts.target, gtVersion, opts);
  }

  if (opts.scopes.has('style')) {
    mirrorDirectory('gt-code-style', opts.target, opts);
    syncSingleFile('.editorconfig', '.editorconfig', opts.target, opts);
    syncSingleFile('frontend/.prettierrc.json', 'frontend/.prettierrc.json', opts.target, opts);
  }

  if (opts.scopes.has('frontend')) {
    mirrorDirectory('frontend/src/app/lib', opts.target, opts);
    syncSingleFile('frontend/src/moment-locales.d.ts', 'frontend/src/moment-locales.d.ts', opts.target, opts);
    syncSingleFile('frontend/src/test-setup.ts', 'frontend/src/test-setup.ts', opts.target, opts);
    syncSingleFile('frontend/tsconfig.spec.json', 'frontend/tsconfig.spec.json', opts.target, opts);
    syncSingleFile('frontend/vitest.config.mts', 'frontend/vitest.config.mts', opts.target, opts);
    syncSingleFile(
      'frontend/scripts/fix-optimus-menubar-tracking.mjs',
      'frontend/scripts/fix-optimus-menubar-tracking.mjs',
      opts.target,
      opts
    );
  }

  if (opts.scopes.has('baseline')) {
    syncSingleFile(BASELINE_REL_SRC, BASELINE_REL_DST, opts.target, opts);
  }

  runCompatibilityNotes(opts.target, gtVersion, opts);
  console.log(opts.dryRun ? '\nDry run complete.' : '\nSync complete.');
}

main();
