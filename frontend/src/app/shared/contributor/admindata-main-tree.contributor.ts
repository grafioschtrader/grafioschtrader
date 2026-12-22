import { requireInitialized } from '../../lib/helper/required-state';
import { Injectable } from '@angular/core';
import { inject } from '@angular/core';
import { Observable, of } from 'rxjs';
import { MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { TranslateService } from '@ngx-translate/core';
import { MainTreeContributor } from '../../lib/maintree/contributor/main-tree-contributor.interface';
import { TreeNodeType } from '../maintree/types/tree.node.type';
import { TypeNodeData } from '../../lib/maintree/types/type.node.data';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppSettings } from '../app.settings';
import { AuditHelper } from '../../lib/helper/audit.helper';
import { LibDataMainTreeContributor } from '../../lib/maintree/contributor/lib-data-main-tree.contributor';
import { BaseSettings } from '../../lib/base.settings';

/**
 * Contributor for Admin Data nodes (Trading Calendar, Global Settings, etc.)
 * These nodes are available to admin users.
 */
@Injectable()
export class AdminDataMainTreeContributor extends MainTreeContributor {
  private translateService = inject(TranslateService);
  private globalParamService = inject(GlobalparameterService);

  private initializedRootNode?: TreeNode;

  private get rootNode(): TreeNode {
    return requireInitialized(this.initializedRootNode, 'AdminDataMainTreeContributor.rootNode');
  }

  private set rootNode(value: TreeNode) {
    this.initializedRootNode = value;
  }

  getTreeOrder(): number {
    return 4; // AdminData is last
  }

  override isEnabled(): boolean {
    // Admin data is always enabled but visibility is controlled by content
    return true;
  }

  getRootNodes(): Observable<TreeNode[]> {
    this.rootNode = {
      label: 'ADMIN_DATA',
      expanded: true,
      children: [],
      data: new TypeNodeData(TreeNodeType.AdminDataRoot, this.addMainRoute(AppSettings.USER_MESSAGE_KEY), null, null)
    };
    this.addAdminDataChildren();
    this.setLangTransNode(this.rootNode);
    return of([this.rootNode]);
  }

  refreshNodes(rootNode: TreeNode): Observable<void> {
    // Admin data is mostly static, no refresh needed
    return of(void 0);
  }

  getContextMenuItems(treeNode: TreeNode, parentNodeData: any, selectedNodeData: any): MenuItem[] | null {
    // Admin data nodes don't have context menus
    return null;
  }

  shouldRefreshOnDataChange(processedActionData: ProcessedActionData): boolean {
    // Admin data doesn't need to refresh on data changes
    return false;
  }

  // Private helper methods

  private addAdminDataChildren(): void {
    this.rootNode.children = [];

    this.rootNode.children.push({
      label: 'TRADING_CALENDAR_GLOBAL',
      icon: 'pi pi-calendar',
      data: new TypeNodeData(
        TreeNodeType.NO_MENU,
        this.addMainRoute(AppSettings.TRADING_CALENDAR_GLOBAL_KEY),
        null,
        null,
        null
      )
    });

    this.rootNode.children.push({
      label: 'SECURITY_HISTORY_QUALITY',
      icon: 'pi pi-chart-line',
      data: new TypeNodeData(
        TreeNodeType.NO_MENU,
        this.addMainRoute(AppSettings.SECURITY_HISTORY_QUALITY_KEY),
        null,
        null,
        null
      )
    });

    // Global Settings node defined in lib contributor
    this.rootNode.children.push(LibDataMainTreeContributor.createGlobalSettingsNode());

    // GTNet peer-to-peer network for data sharing between Grafioschtrader instances
    this.addGTNetToTree();

    // Task Data Monitor node defined in lib contributor
    this.rootNode.children.push(LibDataMainTreeContributor.createTaskDataMonitorNode());

    // Tax Data management
    this.rootNode.children.push({
      label: 'TAX_DATA',
      icon: 'pi pi-file',
      data: new TypeNodeData(TreeNodeType.NO_MENU, this.addMainRoute(AppSettings.TAX_DATA_KEY), null, null, null)
    });

    if (AuditHelper.hasAdminRole(this.globalParamService)) {
      this.rootNode.children.push(this.createAdminOnlyNode());
    }
  }

  /** Keep the general administration tabs on the parent and group the look-through tools below it. */
  private createAdminOnlyNode(): TreeNode {
    const admin = LibDataMainTreeContributor.createAdminOnlyNode();
    if (this.globalParamService.useSector()) {
      admin.expanded = true;
      admin.children = [
        {
          label: 'LOOK_THROUGH',
          icon: 'pi pi-eye',
          data: new TypeNodeData(
            TreeNodeType.NO_MENU,
            this.addMainRoute(AppSettings.LOOK_THROUGH_ADMIN_KEY),
            null,
            null
          )
        }
      ];
    }
    return admin;
  }

  private addGTNetToTree(): void {
    // Only add GTNet if feature is enabled
    if (!this.globalParamService.useGtnet()) {
      return;
    }
    const gtNetNode: TreeNode = {
      expanded: true,
      children: [],
      label: 'GT_NET_NET_AND_MESSAGE',
      icon: 'pi pi-globe',
      data: new TypeNodeData(TreeNodeType.NO_MENU, this.addMainRoute(AppSettings.GT_NET_TAB_MENU_KEY), null, null, null)
    };

    if (AuditHelper.hasAdminRole(this.globalParamService)) {
      (gtNetNode.children ??= []).push({
        label: 'GT_NET_MESSAGE_ANSWER',
        icon: 'pi pi-reply',
        data: new TypeNodeData(
          TreeNodeType.NO_MENU,
          this.addMainRoute(BaseSettings.GT_NET_MESSAGE_ANSWER_KEY),
          null,
          null,
          null
        )
      });
    }

    (gtNetNode.children ??= []).push({
      label: 'GT_NET_EXCHANGE',
      icon: 'pi pi-arrows-h',
      data: new TypeNodeData(TreeNodeType.NO_MENU, this.addMainRoute(AppSettings.GT_NET_EXCHANGE_KEY), null, null, null)
    });

    const logEnabled = this.globalParamService.isGNetLogEnabled();
    (gtNetNode.children ??= []).push({
      label: 'GT_NET_EXCHANGE_LOG',
      icon: 'pi pi-list',
      styleClass: logEnabled ? '' : 'p-disabled',
      selectable: logEnabled,
      data: new TypeNodeData(
        TreeNodeType.NO_MENU,
        this.addMainRoute(BaseSettings.GT_NET_EXCHANGE_LOG_KEY),
        null,
        null,
        null
      )
    });

    (this.rootNode.children ??= []).push(gtNetNode);
  }

  private setLangTransNode(treeNode: TreeNode): void {
    this.setLangTrans(treeNode.label, treeNode);
    if (treeNode.children) {
      this.setLangTransNodes(treeNode.children);
    }
  }

  private setLangTransNodes(treeNodes: TreeNode[]): void {
    treeNodes.forEach((treeNode) => this.setLangTransNode(treeNode));
  }

  private setLangTrans(key: string | undefined, target: TreeNode, suffix: string = ''): void {
    if (key) this.translateService.get(key).subscribe((translated) => (target.label = translated + suffix));
  }

  private addMainRoute(suffix: string): string {
    return BaseSettings.MAINVIEW_KEY + '/' + suffix;
  }
}
