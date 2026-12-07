import { Component, output, viewChild, input, model } from '@angular/core';

import { TranslateModule } from '@ngx-translate/core';
import { AccordionModule } from '@openng/optimus-ui/accordion';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ExchangeKindTypeInfo, GNet, GNetMaintenanceWindow } from '../model/gnet';
import { GNetMessage } from '../model/gnet.message';
import { GNetConfigEntityTableComponent } from './gnet-config-entity-table.component';
import { GNetMaintenanceWindowTableComponent } from './gnet-maintenance-window-table.component';
import { GNetMessageTreeTableComponent } from './gnet-message-treetable.component';
import { GNetMessageAttemptView } from '../model/gnet-message-attempt';
import { GNetMessageAttemptTableComponent } from './gnet-message-attempt-table.component';

/**
 * Content of an expanded row in the GTNet setup table. It offers the peer's entity configuration, messages,
 * administrator-visible delivery attempts and announced maintenance windows in accordion panels, all closed initially.
 *
 * <p>
 * Every panel header states how many records its panel holds, so whether there is anything to see is answered without
 * opening it. A panel with nothing in it is disabled rather than hidden, which keeps the panels in a stable order.
 * </p>
 *
 * <p>
 * The content of a panel is removed from the DOM while the panel is closed, because an Optimus accordion keeps its
 * content mounted. Only this way are the three tables built when the user opens a panel, and not all at once the
 * moment the row is expanded.
 * </p>
 */
@Component({
  selector: 'gnet-expanded',
  imports: [
    TranslateModule,
    AccordionModule,
    GNetConfigEntityTableComponent,
    GNetMaintenanceWindowTableComponent,
    GNetMessageTreeTableComponent,
    GNetMessageAttemptTableComponent
  ],
  template: `
    @let gnetMessagesValue = gnetMessages();
    @let maintenanceWindowsValue = maintenanceWindows();
    @let messageAttemptsValue = messageAttempts();

    <p-accordion [multiple]="true" [value]="openPanels()" (valueChange)="onPanelsChange($event)">
      <p-accordion-panel [value]="PANEL_ENTITIES" [disabled]="entityCount === 0">
        <p-accordion-header>
          <h5>{{ 'GT_NET_CONFIG_ENTITY_TABLE' | translate }} ({{ entityCount }})</h5>
        </p-accordion-header>
        <p-accordion-content>
          @if (isOpen(PANEL_ENTITIES)) {
            <gnet-config-entity-table
              [gnetEntities]="gnet()?.gnetEntities ?? []"
              [exchangeKindTypes]="exchangeKindTypes()"
              (dataChanged)="configEntityDataChanged.emit($event)" />
          }
        </p-accordion-content>
      </p-accordion-panel>

      <p-accordion-panel [value]="PANEL_MESSAGES" [disabled]="messageCount() === 0">
        <p-accordion-header>
          <h5>{{ 'GT_NET_MESSAGE' | translate }} ({{ messageCount() }})</h5>
        </p-accordion-header>
        <p-accordion-content>
          @if (isOpen(PANEL_MESSAGES)) {
            @if (loading()) {
              <div style="padding: 1rem; text-align: center;">
                <i class="pi pi-spinner pi-spin gt-icon"></i> {{ 'LOADING' | translate }}...
              </div>
            } @else if (gnetMessagesValue?.length) {
              <gnet-message-treetable
                [gnetMessages]="gnetMessagesValue"
                [incomingPendingIds]="incomingPendingIds()"
                [outgoingPendingIds]="outgoingPendingIds()"
                [formDefinitions]="formDefinitions() ?? {}"
                (dataChanged)="messageDataChanged.emit($event)" />
            }
          }
        </p-accordion-content>
      </p-accordion-panel>

      @if (canAdministerGNet()) {
        <p-accordion-panel [value]="PANEL_ATTEMPTS" [disabled]="messageAttemptCount() === 0">
          <p-accordion-header>
            <h5>{{ 'DELIVERY_ATTEMPTS' | translate }} ({{ messageAttemptCount() }})</h5>
          </p-accordion-header>
          <p-accordion-content>
            @if (isOpen(PANEL_ATTEMPTS)) {
              @if (loading()) {
                <div style="padding: 1rem; text-align: center;">
                  <i class="pi pi-spinner pi-spin gt-icon"></i> {{ 'LOADING' | translate }}...
                </div>
              } @else if (messageAttemptsValue?.length) {
                <gnet-message-attempt-table [messageAttempts]="messageAttemptsValue" />
              }
            }
          </p-accordion-content>
        </p-accordion-panel>
      }

      <p-accordion-panel [value]="PANEL_WINDOWS" [disabled]="maintenanceWindowCount() === 0">
        <p-accordion-header>
          <h5>{{ 'GT_NET_MAINTENANCE_WINDOW' | translate }} ({{ maintenanceWindowCount() }})</h5>
        </p-accordion-header>
        <p-accordion-content>
          @if (isOpen(PANEL_WINDOWS)) {
            @if (loading()) {
              <div style="padding: 1rem; text-align: center;">
                <i class="pi pi-spinner pi-spin gt-icon"></i> {{ 'LOADING' | translate }}...
              </div>
            } @else if (maintenanceWindowsValue?.length) {
              <gnet-maintenance-window-table [maintenanceWindows]="maintenanceWindowsValue" />
            }
          }
        </p-accordion-content>
      </p-accordion-panel>
    </p-accordion>
  `
})
export class GNetExpandedComponent {
  /** The peer of the expanded row. */
  readonly gnet = input<GNet>();
  readonly exchangeKindTypes = input<ExchangeKindTypeInfo[]>([]);
  /** Messages of this peer, loaded by the parent when the row was expanded. */
  readonly gnetMessages = input<GNetMessage[]>([]);
  /** Maintenance windows of this peer, loaded by the parent when the row was expanded. */
  readonly maintenanceWindows = input<GNetMaintenanceWindow[]>([]);
  /** Per-target outcomes of outgoing messages stored under this row. */
  readonly messageAttempts = input<GNetMessageAttemptView[]>([]);
  /** Number of messages, known before they are loaded so the header can show it. */
  readonly messageCount = input(0);
  /** Number of announced windows, likewise known in advance. */
  readonly maintenanceWindowCount = input(0);
  readonly messageAttemptCount = input(0);
  readonly canAdministerGNet = input(false);
  readonly incomingPendingIds = input<Set<number>>(new Set());
  readonly outgoingPendingIds = input<Set<number>>(new Set());
  readonly formDefinitions = input<{
    [type: string]: ClassDescriptorInputAndShow;
  }>();
  /** True while the parent is still fetching the lazily loaded panels. */
  readonly loading = input(false);

  readonly configEntityDataChanged = output<ProcessedActionData>();
  readonly messageDataChanged = output<ProcessedActionData>();

  /**
   * The message tree table, present only while its panel is open. The setup table cannot query it directly — a
   * ViewChildren query does not reach across a component boundary — so the reset is delegated through here.
   */
  readonly messageTreeTable = viewChild(GNetMessageTreeTableComponent);

  readonly PANEL_ENTITIES = 'entities';
  readonly PANEL_MESSAGES = 'messages';
  readonly PANEL_ATTEMPTS = 'attempts';
  readonly PANEL_WINDOWS = 'windows';

  /**
   * The panels the user has opened. All panels start closed. Kept by the parent, because a reload of the setup table
   * recreates this component and would otherwise close every panel.
   */
  readonly openPanels = model<string[]>([]);

  /** Number of entity configurations of this peer. */
  get entityCount(): number {
    return this.gnet()?.gnetEntities?.filter((entity) => entity.gnetConfigEntity != null).length ?? 0;
  }

  /**
   * Determines whether a panel is currently open. Used to create the panel content only on demand.
   *
   * @param panel the value of the panel in question
   * @returns true when the panel is open and its content must be rendered
   */
  isOpen(panel: string): boolean {
    return this.openPanels().includes(panel);
  }

  /**
   * Records which panels are open after the user toggled one.
   *
   * @param panels the values of the panels which are now open
   */
  onPanelsChange(panels: string | number | string[] | number[] | null | undefined): void {
    this.openPanels.set((panels == null ? [] : Array.isArray(panels) ? panels : [panels]).map(String));
  }

  /** Clears the selection of the message tree table, if that panel is open at all. */
  clearMessageSelection(): void {
    this.messageTreeTable()?.clearSelection();
  }
}
