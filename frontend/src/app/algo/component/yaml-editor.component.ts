import {
  AfterViewInit,
  Component,
  ElementRef,
  OnDestroy,
  signal,
  output,
  viewChild,
  input,
  model,
  effect,
  untracked,
  inject,
  Injector,
  OnInit
} from '@angular/core';
import * as yaml from 'js-yaml';
import { HttpClient } from '@angular/common/http';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { firstValueFrom, Subject, takeUntil } from 'rxjs';
import { BaseService } from '../../lib/login/service/base.service';
import { BaseSettings } from '../../lib/base.settings';
import { ThemeService } from '../../lib/theme/theme.service';

export interface YamlDiagnostic {
  category: string;
  message: string;
  path?: string;
  line?: number;
  column?: number;
}

/**
 * Wrapper component for the Monaco Editor with YAML language support.
 * Provides syntax highlighting, code folding, YAML syntax validation,
 * and JSON Schema-based autocompletion and hover documentation.
 *
 * Monaco is loaded lazily via its AMD loader from the /vs/ assets directory
 * on first use and cached globally for subsequent instances.
 */
@Component({
  selector: 'yaml-editor',
  imports: [ButtonModule, TranslateModule],
  template: `
    <div
      #editorContainer
      [style.height]="height()"
      style="border: 1px solid var(--p-content-border-color); border-radius: 4px;"></div>
    @if (format()) {
      <button
        type="button"
        pButton
        severity="secondary"
        class="mt-2"
        [disabled]="validating"
        (click)="validateForSubmit()">
        {{ 'YAML_VALIDATE' | translate }}
      </button>
    }
    <div aria-live="polite" class="mt-2">
      @for (error of diagnostics(); track $index) {
        <div role="alert" class="text-danger-emphasis">
          {{ error.category === 'REQUEST' ? (error.message | translate) : error.message }}
          @if (error.line) {
            <span>{{ 'YAML_LOCATION' | translate: { line: error.line, column: error.column } }}</span>
          }
        </div>
      }
      @if (validated() && diagnostics().length === 0) {
        <div>
          {{ (format() === 'CUSTODY' || format() === 'CALENDAR' ? 'YAML_STRUCTURE_VALID' : 'YAML_VALID') | translate }}
        </div>
      }
    </div>
  `
})
export class YamlEditorComponent extends BaseService implements AfterViewInit, OnDestroy, OnInit {
  private http = inject(HttpClient) ?? null;

  readonly editorContainer = viewChild.required<ElementRef<HTMLDivElement>>('editorContainer');

  readonly format = input<'FEES' | 'FEES_ACCOUNT' | 'TOKENS' | 'CALENDAR' | 'TAXES' | 'STRATEGY' | 'CUSTODY'>();
  readonly activatable = input(true);
  readonly syntaxValidChange = output<boolean>();
  readonly validationPendingChange = output<boolean>();
  readonly diagnostics = signal<YamlDiagnostic[]>([]);
  readonly validated = signal(false);
  private readonly validationPending = signal(false);
  private readonly syntaxValidity = signal(true);
  private readonly destroyed$ = new Subject<void>();

  /** Keep the boolean API used by the hosting dialogs while tracking their template reads. */
  get syntaxValid(): boolean {
    return this.syntaxValidity();
  }

  get validating(): boolean {
    return this.validationPending();
  }
  set validating(value: boolean) {
    if (this.validationPending() !== value) {
      this.validationPending.set(value);
      this.validationPendingChange.emit(value);
    }
  }
  private revision = 0;
  private destroyed = false;

  ngOnInit(): void {
    effect(
      () => {
        this.format();
        this.activatable();
        untracked(() => this.invalidateValidation());
      },
      { injector: this.renderInjector }
    );
    effect(
      () => {
        const value = this.value() ?? '';
        untracked(() => {
          if (this._value !== value) this.invalidateValidation();
          this._value = value;
          if (this.editor && this.editor.getValue() !== value) this.editor.setValue(value);
        });
      },
      { injector: this.renderInjector }
    );
    // setTheme restyles the existing editor, so unsaved text and the cursor position stay.
    effect(
      () => {
        const theme = this.monacoTheme();
        untracked(() => {
          const monaco = (window as any).monaco;
          if (this.editor && monaco) monaco.editor.setTheme(theme);
        });
      },
      { injector: this.renderInjector }
    );
  }

  /** Monaco theme matching the active color scheme. */
  private monacoTheme(): 'vs' | 'vs-dark' {
    return this.themeService.isDark() ? 'vs-dark' : 'vs';
  }

  private invalidateValidation(): void {
    this.revision++;
    this.diagnostics.set([]);
    this.validated.set(false);
    this.validating = false;
  }

  /** Synchronous syntax check also guards Save during the typing debounce. */
  checkSyntax(): boolean {
    this.diagnostics.set([]);
    try {
      if (this.value()?.trim()) yaml.load(this.value());
      this.syntaxValidity.set(true);
    } catch (error: any) {
      this.syntaxValidity.set(false);
      this.diagnostics.set([
        {
          category: 'SYNTAX',
          message: error.reason || 'Invalid YAML',
          line: error.mark ? error.mark.line + 1 : undefined,
          column: error.mark ? error.mark.column + 1 : undefined
        }
      ]);
    }
    this.syntaxValidChange.emit(this.syntaxValid);
    return this.syntaxValid;
  }

  /** Validates the exact current text. A response for an older revision never permits a save. */
  async validateForSubmit(): Promise<boolean> {
    clearTimeout(this.validationTimer);
    if (!this.checkSyntax()) return false;
    const format = this.format();
    if (!format || !this.http) return true;
    const revision = ++this.revision;
    const text = this.value() ?? '';
    this.validating = true;
    this.validated.set(false);
    try {
      const errors = await firstValueFrom(
        this.http
          .post<YamlDiagnostic[]>(
            `${BaseSettings.API_ENDPOINT}yaml/validate`,
            { format: format, yaml: text, activatable: this.activatable() },
            this.getHeaders()
          )
          .pipe(takeUntil(this.destroyed$))
      );
      if (this.destroyed || revision !== this.revision || text !== (this.value() ?? '')) return false;
      this.diagnostics.set(errors);
      this.validated.set(true);
      return errors.length === 0;
    } catch {
      if (!this.destroyed && revision === this.revision)
        this.diagnostics.set([{ category: 'REQUEST', message: 'YAML_VALIDATION_UNAVAILABLE' }]);
      return false;
    } finally {
      if (revision === this.revision) this.validating = false;
    }
  }

  readonly height = input('500px');

  readonly value = model('');

  /** JSON Schema object for autocompletion and hover documentation */
  readonly schema = input<any>(undefined);

  /**
   * Optional map of YAML field names to completion items for inline value autocompletion.
   * When the cursor is positioned in the value portion of a matching field (after the colon),
   * these completions are offered in addition to schema-based suggestions.
   *
   * Each entry maps a field name (e.g., 'condition', 'expression') to an array of
   * {@link YamlFieldCompletion} objects describing variables, functions, or keywords.
   */
  readonly fieldCompletions = input<{
    [fieldName: string]: YamlFieldCompletion[];
  }>();

  private readonly renderInjector = inject(Injector);
  private readonly themeService = inject(ThemeService);
  private _value = '';
  private editor: any;
  private validationTimer: any;
  private completionDisposable: any;
  private hoverDisposable: any;

  /** Tracks whether Monaco AMD loader has been loaded globally */
  private static monacoLoadPromise: Promise<any> | null = null;

  ngAfterViewInit(): void {
    this.initMonaco();
  }

  private async initMonaco(): Promise<void> {
    const monaco = await YamlEditorComponent.ensureMonacoLoaded();
    if (!this.destroyed) this.createEditor(monaco);
  }

  /**
   * Loads Monaco via its AMD loader from /vs/ assets. The loader and all Monaco modules
   * are served from the assets directory configured in angular.json. This avoids bundler
   * compatibility issues with Monaco's web workers.
   */
  private static ensureMonacoLoaded(): Promise<any> {
    if ((window as any).monaco) {
      return Promise.resolve((window as any).monaco);
    }
    if (YamlEditorComponent.monacoLoadPromise) {
      return YamlEditorComponent.monacoLoadPromise;
    }
    YamlEditorComponent.monacoLoadPromise = new Promise<any>((resolve, reject) => {
      const win = window as any;
      if (win.require?.config) {
        YamlEditorComponent.requireMonaco(resolve);
        return;
      }
      const loaderUrl = new URL('vs/loader.js', document.baseURI).toString();
      const script = document.createElement('script');
      script.src = loaderUrl;
      script.onload = () => YamlEditorComponent.requireMonaco(resolve);
      script.onerror = () => reject(new Error('Failed to load Monaco loader from ' + loaderUrl));
      document.head.appendChild(script);
    });
    return YamlEditorComponent.monacoLoadPromise;
  }

  private static requireMonaco(resolve: (m: any) => void): void {
    const req = (window as any).require;
    const basePath = new URL('.', document.baseURI).toString();
    req.config({ paths: { vs: basePath + 'vs' } });
    req(['vs/editor/editor.main'], (monaco: any) => {
      (window as any).monaco = monaco;
      resolve(monaco);
    });
  }

  private createEditor(monaco: any): void {
    this.editor = monaco.editor.create(this.editorContainer().nativeElement, {
      value: this._value,
      language: 'yaml',
      theme: this.monacoTheme(),
      minimap: { enabled: false },
      wordWrap: 'on',
      lineNumbers: 'on',
      scrollBeyondLastLine: false,
      automaticLayout: true,
      tabSize: 2,
      fontSize: 13,
      renderWhitespace: 'selection',
      folding: true,
      foldingStrategy: 'indentation',
      suggest: { showWords: false },
      quickSuggestions: { other: true, comments: false, strings: true }
    });

    this.editor.onDidChangeModelContent(() => {
      this.invalidateValidation();
      this._value = this.editor.getValue();
      this.checkSyntax();
      this.value.set(this._value);
      this.scheduleValidation(monaco);
    });

    this.registerCompletionProvider(monaco);
    this.registerHoverProvider(monaco);
    this.scheduleValidation(monaco);
  }

  /**
   * Debounced YAML validation using js-yaml. Parses the editor content and sets
   * Monaco error markers for any syntax errors found.
   */
  private scheduleValidation(monaco: any): void {
    clearTimeout(this.validationTimer);
    this.validationTimer = setTimeout(() => this.validateYaml(monaco), 500);
  }

  private validateYaml(monaco: any): void {
    const model = this.editor?.getModel();
    if (!model) return;

    this.checkSyntax();
    const content = model.getValue();
    const markers: any[] = [];

    if (content.trim()) {
      try {
        yaml.load(content);
      } catch (e: any) {
        if (e.mark) {
          // js-yaml may point just beyond the document at EOF; Monaco only accepts existing model lines.
          const lineNumber = Math.min((e.mark.line || 0) + 1, model.getLineCount());
          const endColumn = model.getLineMaxColumn(lineNumber);
          markers.push({
            severity: monaco.MarkerSeverity.Error,
            message: e.reason || 'YAML syntax error',
            startLineNumber: lineNumber,
            startColumn: Math.min((e.mark.column || 0) + 1, endColumn),
            endLineNumber: lineNumber,
            endColumn
          });
        }
      }
    }

    monaco.editor.setModelMarkers(model, 'yaml-validation', markers);
  }

  /**
   * Registers a completion provider for YAML that suggests property names and enum values
   * based on the provided JSON Schema. Context is determined by analyzing indentation
   * and parent keys in the YAML structure.
   */
  private registerCompletionProvider(monaco: any): void {
    const editorModel = this.editor.getModel();
    this.completionDisposable = monaco.languages.registerCompletionItemProvider('yaml', {
      triggerCharacters: ['\n', ' ', ':'],
      provideCompletionItems: (model: any, position: any) => {
        if (model !== editorModel) return { suggestions: [] };
        const suggestions: any[] = [];
        const lineContent = model.getLineContent(position.lineNumber);
        const indent = lineContent.search(/\S|$/);
        const word = model.getWordUntilPosition(position);
        const range = {
          startLineNumber: position.lineNumber,
          endLineNumber: position.lineNumber,
          startColumn: word.startColumn,
          endColumn: word.endColumn
        };

        // Schema-based property suggestions (checked at invocation time, not registration)
        const properties = this.getEffectiveProperties(this.findSchemaContext(model, position.lineNumber, indent));

        const afterColon = lineContent.indexOf(':') >= 0 && position.column > lineContent.indexOf(':') + 1;
        if (properties && !afterColon) {
          for (const [key, prop] of Object.entries<any>(properties)) {
            const detail = this.getPropertyDetail(prop);
            suggestions.push({
              label: key,
              kind: monaco.languages.CompletionItemKind.Property,
              insertText: this.getInsertText(key, prop),
              detail,
              documentation: prop.description || this.resolveRefDescription(prop),
              range
            });
          }
        }

        // If we're after a colon, suggest enum values and field completions. The optional dash is what makes this
        // work on the first line of a sequence item, such as "- type: pct_gain" inside a scale-out plan.
        if (afterColon) {
          const keyMatch = lineContent.match(/^\s*(?:-\s+)?(\w+)\s*:/);
          if (keyMatch) {
            const fieldName = keyMatch[1];
            if (properties) {
              const fieldSchema = properties[fieldName] || this.findFieldInSchema(fieldName);
              if (fieldSchema) {
                const resolved = fieldSchema.$ref ? this.resolveRef(fieldSchema.$ref) : fieldSchema;
                this.addSchemaValueSuggestions(monaco, suggestions, resolved, range);
              }
            }

            // Offer field-specific inline completions (e.g., EvalEx variables/functions)
            const path = this.fieldPath(model, position.lineNumber, fieldName);
            const fieldCompletions = this.fieldCompletions();
            const completions = fieldCompletions?.[path] ?? fieldCompletions?.[fieldName];
            if (completions) {
              for (const c of completions) {
                const kindKey = c.kind || 'Variable';
                suggestions.push({
                  label: c.label,
                  kind: monaco.languages.CompletionItemKind[kindKey] ?? monaco.languages.CompletionItemKind.Variable,
                  insertText: c.insertText,
                  insertTextRules: c.isSnippet
                    ? monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet
                    : undefined,
                  detail: c.detail,
                  documentation: c.documentation,
                  range
                });
              }
            }
          }
        } else {
          // Array scalars such as requiredInputs are written on their own sequence lines ("- issuerCountry"), so
          // there is no field name after a colon from which the normal value-completion path could infer the schema.
          const arrayItem = lineContent.match(/^\s*-\s*[\w-]*$/);
          if (arrayItem) {
            const itemSchema = this.findArrayItemSchema(model, position.lineNumber, indent);
            this.addSchemaValueSuggestions(monaco, suggestions, itemSchema, range);
          }
        }

        return { suggestions };
      }
    });
  }

  /** Property path with sequence indexes omitted, for domain-specific expression environments. */
  private fieldPath(model: any, lineNumber: number, field: string): string {
    const keys = [field];
    const current = model.getLineContent(lineNumber).match(/^(\s*)(-\s+)?/);
    let indent = current[0].length;
    for (let i = lineNumber - 1; i >= 1; i--) {
      const match = model.getLineContent(i).match(/^(\s*)(-\s+)?([^:#]+?)\s*:/);
      if (!match) continue;
      const parentIndent = match[1].length + (match[2]?.length ?? 0);
      if (parentIndent < indent) {
        keys.unshift(match[3].trim().replace(/^['"]|['"]$/g, ''));
        indent = parentIndent;
      }
    }
    return keys.join('.');
  }

  /**
   * Walks up the YAML structure from the current line to determine which schema
   * definition corresponds to the current cursor position.
   *
   * A key introduced by a sequence dash, such as "- id: t1" of a scale-out tranche, sits two columns further right
   * than the dash. Comparing that column rather than the dash column is what places the keys of a list item under
   * the schema of the array items, and keeps the item's own siblings from being mistaken for its parents.
   */
  private findSchemaContext(model: any, lineNumber: number, currentIndent: number): any {
    if (currentIndent === 0) {
      return this.schema();
    }

    // Walk upward to find parent keys
    const parentKeys: string[] = [];
    let targetIndent = currentIndent;
    for (let i = lineNumber - 1; i >= 1; i--) {
      const line = model.getLineContent(i);
      if (!line.trim()) continue;
      const keyMatch = line.match(/^(\s*)(-\s+)?([^:#]+?)\s*:/);
      if (!keyMatch) continue;
      const keyIndent = keyMatch[1].length + (keyMatch[2]?.length ?? 0);
      if (keyIndent < targetIndent) {
        parentKeys.unshift(keyMatch[3].trim().replace(/^['"]|['"]$/g, ''));
        targetIndent = keyIndent;
        if (keyIndent === 0) break;
      }
    }

    // Traverse schema following parent keys
    let context: any = this.schema();
    for (const key of parentKeys) {
      const prop = this.getEffectiveProperties(context)?.[key] ?? context?.additionalProperties;
      if (!prop || typeof prop !== 'object') break;
      if (prop.$ref) {
        context = this.resolveRef(prop.$ref);
      } else if (prop.properties) {
        context = prop;
      } else if (prop.type === 'array' && prop.items) {
        context = prop.items.$ref ? this.resolveRef(prop.items.$ref) : prop.items;
      } else {
        break;
      }
    }

    return context;
  }

  /**
   * Extracts the effective properties map from a schema node. If the node has direct
   * properties, returns them. Otherwise merges properties from oneOf/anyOf branches,
   * which is needed for schemas like the fee model that use oneOf at the root level.
   */
  private getEffectiveProperties(schemaNode: any): { [key: string]: any } | null {
    if (!schemaNode) return null;
    if (schemaNode.properties) return schemaNode.properties;

    const branches = schemaNode.oneOf || schemaNode.anyOf;
    if (Array.isArray(branches)) {
      const merged: { [key: string]: any } = {};
      for (const branch of branches) {
        const resolved = branch.$ref ? this.resolveRef(branch.$ref) : branch;
        if (resolved?.properties) {
          Object.assign(merged, resolved.properties);
        }
      }
      return Object.keys(merged).length > 0 ? merged : null;
    }

    return null;
  }

  private resolveRef(ref: string): any {
    const prefix = ref?.startsWith('#/$defs/')
      ? '#/$defs/'
      : ref?.startsWith('#/definitions/')
        ? '#/definitions/'
        : null;
    if (!prefix) return null;
    const defName = ref.substring(prefix.length);
    return (prefix === '#/$defs/' ? this.schema()?.$defs : this.schema()?.definitions)?.[defName];
  }

  /** Returns the schema of a scalar sequence item below the nearest enclosing array property. */
  private findArrayItemSchema(model: any, lineNumber: number, currentIndent: number): any {
    for (let i = lineNumber - 1; i >= 1; i--) {
      const line = model.getLineContent(i);
      if (!line.trim()) continue;
      const keyMatch = line.match(/^(\s*)([^:#]+?)\s*:/);
      if (!keyMatch || keyMatch[1].length >= currentIndent) continue;

      const context = this.findSchemaContext(model, i, keyMatch[1].length);
      const property = this.getEffectiveProperties(context)?.[keyMatch[2]];
      const resolved = property?.$ref ? this.resolveRef(property.$ref) : property;
      if (resolved?.type === 'array') {
        return resolved.items?.$ref ? this.resolveRef(resolved.items.$ref) : resolved.items;
      }
      return null;
    }
    return null;
  }

  /** Adds enum and constant values from a schema node to a Monaco suggestion list. */
  private addSchemaValueSuggestions(monaco: any, suggestions: any[], schemaNode: any, range: any): void {
    if (!schemaNode) return;
    const values =
      schemaNode.enum ?? (Object.prototype.hasOwnProperty.call(schemaNode, 'const') ? [schemaNode.const] : []);
    for (const value of values) {
      suggestions.push({
        label: String(value),
        kind: monaco.languages.CompletionItemKind.EnumMember,
        insertText: String(value),
        documentation: schemaNode.description,
        range
      });
    }
  }

  private resolveRefDescription(prop: any): string {
    if (prop.$ref) {
      const resolved = this.resolveRef(prop.$ref);
      return resolved?.description || '';
    }
    return '';
  }

  private getPropertyDetail(prop: any): string {
    if (prop.$ref) {
      const name = prop.$ref.split('/').pop();
      return `object (${name})`;
    }
    if (prop.enum) return `enum: [${prop.enum.join(', ')}]`;
    if (prop.type === 'array') return 'array';
    if (prop.type)
      return Array.isArray(prop.type) ? prop.type.filter((t: string) => t !== 'null').join(' | ') : prop.type;
    return '';
  }

  private getInsertText(key: string, prop: any): string {
    if (prop.$ref || prop.properties) return key + ':\n  ';
    if (prop.type === 'array') return key + ':\n  - ';
    if (prop.type === 'boolean') return key + ': ';
    return key + ': ';
  }

  private findFieldInSchema(fieldName: string): any {
    // Search all draft-7 definitions and newer $defs for a property matching the field name.
    const definitions = { ...(this.schema()?.definitions ?? {}), ...(this.schema()?.$defs ?? {}) };
    for (const def of Object.values<any>(definitions)) {
      if (def.properties?.[fieldName]) {
        return def.properties[fieldName];
      }
    }
    return null;
  }

  /**
   * Registers a hover provider that shows JSON Schema descriptions
   * for YAML keys when the user hovers over them.
   */
  private registerHoverProvider(monaco: any): void {
    const editorModel = this.editor.getModel();
    this.hoverDisposable = monaco.languages.registerHoverProvider('yaml', {
      provideHover: (model: any, position: any) => {
        if (model !== editorModel || !this.schema()) return null;
        const lineContent = model.getLineContent(position.lineNumber);
        const keyMatch = lineContent.match(/^(\s*)(-\s+)?([^:#]+?)\s*:/);
        if (!keyMatch) return null;

        const key = keyMatch[3].trim().replace(/^['"]|['"]$/g, '');
        const word = model.getWordAtPosition(position);
        if (!word || word.word !== key) return null;

        const indent = keyMatch[1].length + (keyMatch[2]?.length ?? 0);
        const context = this.findSchemaContext(model, position.lineNumber, indent);
        const prop = this.getEffectiveProperties(context)?.[key];
        if (!prop) return null;

        const resolved = prop.$ref ? this.resolveRef(prop.$ref) : prop;
        const description = prop.description || resolved?.description || '';
        const detail = this.getPropertyDetail(prop);

        const contents = [];
        if (detail) {
          contents.push({ value: '```\n' + key + ': ' + detail + '\n```' });
        }
        if (description) {
          contents.push({ value: description });
        }
        if (resolved?.enum) {
          contents.push({
            value: 'Values: `' + resolved.enum.join('` | `') + '`'
          });
        }

        return contents.length > 0
          ? {
              range: new monaco.Range(position.lineNumber, word.startColumn, position.lineNumber, word.endColumn),
              contents
            }
          : null;
      }
    });
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.revision++;
    this.destroyed$.next();
    this.destroyed$.complete();
    clearTimeout(this.validationTimer);
    this.completionDisposable?.dispose();
    this.hoverDisposable?.dispose();
    this.editor?.dispose();
  }
}

/**
 * Describes a single completion item for inline value autocompletion in YAML string fields.
 * Used with YamlEditorComponent's fieldCompletions input to provide domain-specific suggestions
 * (e.g., EvalEx variables and functions inside condition/expression fields).
 */
export interface YamlFieldCompletion {
  /** Display label shown in the completion list */
  label: string;
  /** Text inserted when the completion is accepted. Use '$0' for cursor placement. */
  insertText: string;
  /** Short detail string shown next to the label (e.g., 'variable', 'function') */
  detail: string;
  /** Longer documentation shown in the detail pane */
  documentation?: string;
  /** Monaco CompletionItemKind name: 'Variable', 'Function', 'Keyword'. Defaults to 'Variable'. */
  kind?: string;
  /** If true, insertText uses snippet syntax (e.g., tab stops with $1, $0) */
  isSnippet?: boolean;
}
