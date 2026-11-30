import { requireInitialized } from '../../helper/required-state';
import { Component, OnInit, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { HelpIds } from '../../help/help.ids';
import { TableCrudSupportMenu } from '../../datashowbase/table.crud.support.menu';
import { GNetMessageAnswer, GNetMessageAnswerCallParam } from '../model/gnet.message.answer';
import { GNetMessageAnswerService } from '../service/gnet.message.answer.service';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { TranslateModule } from '@ngx-translate/core';
import { GlobalparameterService } from '../../services/globalparameter.service';
import { BaseSettings } from '../../base.settings';
import { DataType } from '../../dynamic-form/models/data.type';
import { TranslateValue } from '../../datashowbase/column.config';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { GNetMessageAnswerEditComponent } from './gnet-message-answer-edit.component';
import { GTNetMessageCodeType } from '../model/gnet.message';

/**
 * Table component for displaying and managing GNetMessageAnswer entities.
 * Allows admins to configure automatic response rules for incoming GTNet messages.
 */
@Component({
  selector: 'gnet-message-answer-table',
  imports: [ConfigurableTableComponent, TranslateModule, GNetMessageAnswerEditComponent],
  template: `
    <configurable-table
      [data]="entityList()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [dataKey]="'idGNetMessageAnswer'"
      [selectionMode]="'single'"
      [(selection)]="selectedEntity"
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [scrollable]="false"
      [stripedRows]="true"
      [showGridlines]="true"
      [containerClass]="{
        'data-container': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      [showContextMenu]="(contextMenuItems()?.length ?? 0) > 0"
      [contextMenuItems]="contextMenuItems()"
      [valueGetterFn]="valueGetter"
      (componentClick)="onComponentClick($event)">
      <h4 caption>{{ 'GT_NET_MESSAGE_ANSWER' | translate }}</h4>
    </configurable-table>

    @if (visibleDialog()) {
      <gnet-message-answer-edit
        [visibleDialog]="visibleDialog()"
        [callParam]="callParam"
        (closeDialog)="handleCloseDialog($event)" />
    }
  `,
  providers: [DialogService]
})
export class GNetMessageAnswerTableComponent extends TableCrudSupportMenu<GNetMessageAnswer> implements OnInit {
  private gnetMessageAnswerService: GNetMessageAnswerService = inject(GNetMessageAnswerService);

  private initializedCallParam?: GNetMessageAnswerCallParam;

  get callParam(): GNetMessageAnswerCallParam {
    return requireInitialized(this.initializedCallParam, 'GNetMessageAnswerTableComponent.callParam');
  }

  set callParam(value: GNetMessageAnswerCallParam) {
    this.initializedCallParam = value;
  }

  constructor() {
    super(
      BaseSettings.G_NET_MESSAGE_ANSWER,
      inject(GNetMessageAnswerService),
      inject(GlobalparameterService).hasRole(BaseSettings.ROLE_ADMIN)
        ? TableCrudSupportMenu.ALLOW_ALL_CRUD_OPERATIONS
        : []
    );
  }

  override ngOnInit(): void {
    this.addColumnFeqH(DataType.String, 'requestMsgCode', true, true, {
      translateValues: TranslateValue.NORMAL,
      width: 250
    });
    this.addColumnFeqH(DataType.String, 'responseMsgCode', true, true, {
      translateValues: TranslateValue.NORMAL,
      width: 250
    });
    this.addColumnFeqH(DataType.NumericInteger, 'priority', true, true, {
      width: 80
    });
    this.addColumnFeqH(DataType.String, 'responseMsgConditional', true, true, {
      width: 300
    });
    this.addColumnFeqH(DataType.String, 'responseMsgMessage', true, true, {
      width: 300
    });
    this.addColumnFeqH(DataType.NumericInteger, 'waitDaysApply', true, true, {
      width: 100
    });
    super.ngOnInit();
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_GT_NET_AUTOANSWER;
  }

  override prepareCallParam(entity: GNetMessageAnswer | null): void {
    this.callParam = new GNetMessageAnswerCallParam(entity);
  }

  protected override readData(): void {
    this.gnetMessageAnswerService
      .getAllGNetMessageAnswers()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((data) => {
        // Convert enum values to string names for display
        data.forEach((item) => {
          if (typeof item.requestMsgCode === 'number') {
            item.requestMsgCode = GTNetMessageCodeType[item.requestMsgCode] as any;
          }
          if (typeof item.responseMsgCode === 'number') {
            item.responseMsgCode = GTNetMessageCodeType[item.responseMsgCode] as any;
          }
        });
        this.entityList.set(data);
        this.prepareTableAndTranslate();
        this.createTranslatedValueStoreAndFilterField(data);
        this.refreshSelectedEntity();
      });
  }
}
