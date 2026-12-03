import { previousTreeNode } from '../../lib/maintree/types/tree-node-navigation';
import { Injectable } from '@angular/core';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { inject } from '@angular/core';
import { Observable, of, forkJoin } from 'rxjs';
import { map } from 'rxjs/operators';
import { MenuItem, TreeNode, ConfirmationService } from '@openng/optimus-ui/api';
import { TranslateService } from '@ngx-translate/core';
import { MainTreeContributor } from '../../lib/maintree/contributor/main-tree-contributor.interface';
import { TreeNodeType } from '../../shared/maintree/types/tree.node.type';
import { TypeNodeData } from '../../lib/maintree/types/type.node.data';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { AlgoTopService } from '../service/algo.top.service';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { AlgoTop } from '../model/algo.top';
import { AlgoTopCreate } from '../../entities/backend/algo.top.create';
import { AppSettings } from '../../shared/app.settings';
import { AppHelper } from '../../lib/helper/app.helper';
import { BaseSettings } from '../../lib/base.settings';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { GlobalSessionNames } from '../../lib/global.session.names';
import { FeatureType } from '../../lib/login/model/configuration-with-login';
import { AlgoTopCreateFromPortfolio, AlgoTopCreateFromWatchlist } from '../../entities/backend/algo.top.create';
import { TenantService } from '../../tenant/service/tenant.service';
import { ManageClientService } from '../../lib/manageclient/service/manage-client.service';
import { SimulationContextService } from '../service/simulation.context.service';
import { SimulationTenantCreateDTO, SimulationTenantInfo } from '../model/simulation.tenant';
import { PortfolioService } from '../../portfolio/service/portfolio.service';
import { Cashaccount } from '../../entities/cashaccount';
import { Tenant } from '../../entities/tenant';
import { DataChangedService } from '../../lib/maintree/service/data.changed.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { DialogComponentLoader } from '../../lib/maintree/handler/lazy-dialog';

// Dialogs are loaded on first use, so they stay out of the bundle of the application shell.
const loadAlgoCreateFromPortfolioDynamicDialog: DialogComponentLoader = () =>
  import('../component/algo-create-from-portfolio-dynamic-dialog.component').then(
    (m) => m.AlgoCreateFromPortfolioDynamicDialogComponent
  );

const loadAlgoCreateFromWatchlistDynamicDialog: DialogComponentLoader = () =>
  import('../component/algo-create-from-watchlist-dynamic-dialog.component').then(
    (m) => m.AlgoCreateFromWatchlistDynamicDialogComponent
  );

const loadAlgoRuleStrategyCreateDynamicDialog: DialogComponentLoader = () =>
  import('../component/algo-rule-strategy-create-dynamic-dialog.component').then(
    (m) => m.AlgoRuleStrategyCreateDynamicDialogComponent
  );

const loadAlgoSimulationCreateDynamicDialog: DialogComponentLoader = () =>
  import('../component/algo-simulation-create-dynamic-dialog.component').then(
    (m) => m.AlgoSimulationCreateDynamicDialogComponent
  );

const loadAlgoSimulationRunStartDynamicDialog: DialogComponentLoader = () =>
  import('../component/algo-simulation-run-start-dynamic-dialog.component').then(
    (m) => m.AlgoSimulationRunStartDynamicDialogComponent
  );

/**
 * Contributor for Algo (algorithmic trading) nodes in the main navigation tree.
 * This contributor is conditionally enabled based on feature flags.
 */
@Injectable()
export class AlgoMainTreeContributor extends MainTreeContributor {
  private gps = inject(GlobalparameterService);
  private algoTopService = inject(AlgoTopService);
  private tenantService = inject(TenantService);
  private manageClientService = inject(ManageClientService);
  private simulationContext = inject(SimulationContextService);
  private portfolioService = inject(PortfolioService);
  private messageToastService = inject(MessageToastService);
  private confirmationService = inject(ConfirmationService);
  private translateService = inject(TranslateService);
  private dataChangedService = inject(DataChangedService);

  private simulationTenants: SimulationTenantInfo[] = [];
  /** The strategies of the last tree build; the edit dialog of an environment needs the strategy it belongs to. */
  private algoTops: AlgoTop[] = [];
  /**
   * Strategies for which an environment was created or changed in this session. Every tree refresh rebuilds the
   * strategy nodes, which would otherwise come back collapsed and hide the environment the user just saved.
   */
  private readonly expandedStrategyIds = new Set<number>();
  private monitoringId: number | null = null;

  getTreeOrder(): number {
    return 2; // Algo comes after Watchlist
  }

  /**
   * The root node is shown with rule-based trading or with alerts, because its landing page lists the standalone
   * alerts. Strategies below it and its context menu exist only with rule-based trading.
   */
  override isEnabled(): boolean {
    return this.hasFeature(FeatureType.ALGO) || this.hasFeature(FeatureType.ALERT);
  }

  private hasFeature(featureType: FeatureType): boolean {
    const features = sessionStorage.getItem(GlobalSessionNames.USE_FEATURES);
    return !!features && JSON.parse(features).indexOf(FeatureType[featureType]) >= 0;
  }

  private useAlgo(): boolean {
    return this.hasFeature(FeatureType.ALGO);
  }

  getRootNodes(): Observable<TreeNode[]> {
    const rootNode: TreeNode = {
      expanded: true,
      children: [],
      data: new TypeNodeData(TreeNodeType.AlgoRoot, this.addMainRoute(AppSettings.ALGO_OVERVIEW_KEY), null, null)
    };
    this.setLangTrans('ALGO_OVERVIEW', rootNode);
    return of([rootNode]);
  }

  refreshNodes(rootNode: TreeNode): Observable<void> {
    // With alerts only, the root node carries no strategies and nothing of them is requested.
    if (!this.useAlgo()) {
      (rootNode.children ??= []).splice(0);
      return of(undefined);
    }

    // If we're in a simulation tenant, skip loading simulations (we're already inside one)
    if (this.isInSimulation()) {
      this.monitoringId = null;
      return this.algoTopService.getAlgoTopByIdTenantOrderByName().pipe(
        map((algoTopList) => {
          (rootNode.children ??= []).splice(0);
          for (const algoTop of algoTopList) {
            (rootNode.children ??= []).push(this.createStrategyNode(algoTop));
          }
        })
      );
    }

    return forkJoin([
      this.algoTopService.getAlgoTopByIdTenantOrderByName(),
      this.tenantService.getSimulationTenants(),
      this.tenantService.getTenantAndPortfolio()
    ]).pipe(
      map(([algoTopList, simTenants, tenant]) => {
        this.monitoringId = tenant.idAlgoTop;
        this.simulationTenants = simTenants;
        this.algoTops = algoTopList;
        (rootNode.children ??= []).splice(0);
        for (const algoTop of algoTopList) {
          const treeNode = this.createStrategyNode(algoTop);

          // Add simulation child nodes for this strategy
          const sims = simTenants.filter((s) => s.idAlgoTop === algoTop.idAlgoAssetclassSecurity);
          if (sims.length > 0) {
            if (algoTop.idAlgoAssetclassSecurity !== this.monitoringId) {
              treeNode.icon = 'pi pi-compass';
            }
            treeNode.expanded =
              algoTop.idAlgoAssetclassSecurity != null &&
              this.expandedStrategyIds.has(algoTop.idAlgoAssetclassSecurity);
            treeNode.children = [];
            for (const sim of sims) {
              const startDate = sim.simulationStartDate
                ? AppHelper.getDateByFormat(this.gps, sim.simulationStartDate)
                : this.translateService.instant('SIMULATION_RECREATE_REQUIRED');
              treeNode.children.push({
                label: `${sim.tenantName} — ${startDate}${sim.initializationMode ? ' / ' + this.translateService.instant(sim.initializationMode) : ''}`,
                icon: 'pi pi-box',
                data: new TypeNodeData(
                  TreeNodeType.SimulationEnvironment,
                  this.addMainRoute(AppSettings.SIMULATION_RUN_TAB_MENU_KEY),
                  // The replay panel addresses the environment by its tenant, so the node carries that id into the
                  // route. The serialized entity stays: the switch and delete actions of the context menu read it.
                  sim.idTenant,
                  null,
                  JSON.stringify(sim)
                )
              });
            }
          }

          (rootNode.children ??= []).push(treeNode);
        }
      })
    );
  }

  getContextMenuItems(treeNode: TreeNode, parentNodeData: any, selectedNodeData: any): MenuItem[] | null {
    const typeNodeData = treeNode.data;
    const menuItems: MenuItem[] = [];

    switch (typeNodeData.treeNodeType) {
      case TreeNodeType.AlgoRoot:
        if (!this.useAlgo()) {
          return null;
        }
        if (this.isInSimulation()) {
          menuItems.push({
            label: 'SWITCH_TO_MAIN',
            command: () => this.switchToMainTenant()
          });
        } else if (!this.gps.isReadOnlyUser()) {
          menuItems.push({
            label: 'CREATE|ALGO_PORTFOLIO_STRATEGY' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () =>
              this.callbacks
                ?.handleEdit(
                  loadAlgoRuleStrategyCreateDynamicDialog,
                  null,
                  new AlgoTopCreate(),
                  'ALGO_PORTFOLIO_STRATEGY'
                )
                ?.subscribe((result) => {
                  if (result) {
                    this.callbacks?.refreshTree();
                  }
                })
          });
          menuItems.push({
            label: 'CREATE_STRATEGY_FROM_PORTFOLIO' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () =>
              this.callbacks
                ?.handleEdit(
                  loadAlgoCreateFromPortfolioDynamicDialog,
                  null,
                  new AlgoTopCreateFromPortfolio(),
                  'CREATE_STRATEGY_FROM_PORTFOLIO'
                )
                ?.subscribe((result) => {
                  if (result) {
                    this.callbacks?.refreshTree();
                  }
                })
          });
          menuItems.push({
            label: 'CREATE_STRATEGY_FROM_WATCHLIST' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () =>
              this.callbacks
                ?.handleEdit(
                  loadAlgoCreateFromWatchlistDynamicDialog,
                  null,
                  new AlgoTopCreateFromWatchlist(),
                  'CREATE_STRATEGY_FROM_WATCHLIST'
                )
                ?.subscribe((result) => {
                  if (result) {
                    this.callbacks?.refreshTree();
                  }
                })
          });
        }
        break;

      case TreeNodeType.Strategy:
        if (!this.isInSimulation()) {
          menuItems.push({
            label: 'CREATE_SIMULATION' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () => {
              const algoTop: AlgoTop = JSON.parse(typeNodeData.entityObject);
              // An environment of a strategy that cannot run would only ever produce refused replays.
              if (algoTop.readiness && !algoTop.readiness.readyForReplay) {
                this.messageToastService.showMessage(InfoLevelType.WARNING, algoTop.readiness.issues[0].message);
                return;
              }
              this.openSimulationDialog(algoTop, null, null);
            }
          });
          // The strategy hierarchy is read only inside an environment: it is edited in the user's own portfolio and
          // the simulation is replayed from there.
          if (!this.gps.isReadOnlyUser()) {
            const id = selectedNodeData.idAlgoAssetclassSecurity;
            menuItems.push({
              label: id === this.monitoringId ? 'STOP_PORTFOLIO_MONITORING' : 'USE_FOR_PORTFOLIO_MONITORING',
              command: () => this.assignMonitoring(id === this.monitoringId ? null : id)
            });
            menuItems.push({
              label: 'DELETE|STRATEGY',
              disabled: id === this.monitoringId,
              command: () => this.handleDeleteStrategy(treeNode, selectedNodeData.idAlgoAssetclassSecurity)
            });
          }
        }
        break;

      case TreeNodeType.SimulationEnvironment: {
        const simulation: SimulationTenantInfo = JSON.parse(typeNodeData.entityObject);
        // A replay is started from the main tenant by a user who may write; the backend books its fills as the owner.
        if (!this.isInSimulation() && !this.gps.isReadOnlyUser() && !simulation.active) {
          menuItems.push({
            label: 'SIMULATION_RUN_START' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () => this.handleStartReplay(typeNodeData)
          });
          menuItems.push({ separator: true });
        }
        // While the replay is booking its fills and rebuilding the holdings, the environment can neither be entered
        // nor deleted; the backend refuses both, so neither is offered. The node stays selectable for its figures.
        if (!this.isInSimulation() && !this.gps.isReadOnlyUser() && !simulation.active) {
          menuItems.push({
            label: 'EDIT_SIMULATION' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () => this.handleEditSimulation(simulation)
          });
        }
        if (!simulation.active) {
          menuItems.push({
            label: 'SWITCH_TO_SIMULATION',
            command: () => this.switchToSimulationTenant(simulation.idTenant)
          });
          menuItems.push({
            label: 'DELETE_SIMULATION',
            command: () => this.handleDeleteSimulation(treeNode, simulation.idTenant)
          });
        }
        break;
      }

      default:
        return null;
    }

    TranslateHelper.translateMenuItems(menuItems, this.translateService);
    return menuItems.length > 0 ? menuItems : null;
  }

  shouldRefreshOnDataChange(processedActionData: ProcessedActionData): boolean {
    return processedActionData.data instanceof AlgoTop || processedActionData.data instanceof Tenant;
  }

  override handleDelete(treeNode: TreeNode, id: number): Observable<any> | null {
    if (treeNode.data.treeNodeType === TreeNodeType.Strategy) {
      this.handleDeleteStrategy(treeNode, id);
    }
    return null;
  }

  // Private helper methods

  private createStrategyNode(algoTop: AlgoTop): TreeNode {
    const monitoring = algoTop.idAlgoAssetclassSecurity === this.monitoringId;
    return {
      label:
        algoTop.name == null
          ? undefined
          : monitoring
            ? `${algoTop.name} — ${this.translateService.instant('PORTFOLIO_MONITORING')}`
            : algoTop.name,
      icon: 'pi ' + (monitoring ? 'pi-eye' : 'pi-sitemap'),
      data: new TypeNodeData(
        TreeNodeType.Strategy,
        this.addMainRoute(AppSettings.ALGO_TOP_KEY),
        algoTop.idAlgoAssetclassSecurity,
        null,
        JSON.stringify(algoTop)
      )
    };
  }

  private isInSimulation(): boolean {
    return this.simulationContext.isInSimulation();
  }

  private assignMonitoring(id: number | null): void {
    this.tenantService.assignMonitoring(id).subscribe((tenant) => {
      this.monitoringId = tenant.idAlgoTop;
      this.dataChangedService.dataHasChanged(
        new ProcessedActionData(ProcessedAction.UPDATED, Object.assign(new Tenant(), tenant))
      );
    });
  }

  /**
   * Enters a simulation environment. The session is only rewritten once the backend has authorized the switch, so a
   * rejected request leaves the previous context untouched, and the application is reloaded afterwards: menus, the
   * navigation tree and every open panel are then rebuilt from the new token instead of showing home data under a
   * simulation session.
   *
   * @param simIdTenant - The simulation environment to enter
   */
  private switchToSimulationTenant(simIdTenant: number): void {
    this.manageClientService.switchAndReload(simIdTenant, false, () => this.simulationContext.enter(simIdTenant));
  }

  /** Leaves the simulation environment and returns to the user's own tenant, reloading the application. */
  private switchToMainTenant(): void {
    const mainIdTenant = sessionStorage.getItem(GlobalSessionNames.MAIN_ID_TENANT);
    if (!mainIdTenant) {
      return;
    }
    this.manageClientService.switchAndReload(+mainIdTenant, true, () => this.simulationContext.leave());
  }

  /**
   * Opens the creation dialog on an existing environment, filled with the definition it was created with.
   *
   * @param simulation the environment to change
   */
  private handleEditSimulation(simulation: SimulationTenantInfo): void {
    const algoTop = this.algoTops.find((top) => top.idAlgoAssetclassSecurity === simulation.idAlgoTop);
    if (!algoTop) return;
    this.tenantService
      .getSimulationDefinition(simulation.idTenant)
      .subscribe((definition) => this.openSimulationDialog(algoTop, definition, simulation));
  }

  /**
   * Opens the dialog that creates an environment of a strategy or, given an existing environment and its definition,
   * changes it. The cash accounts and the form definition are loaded first, because the dialog builds its fields from
   * them synchronously.
   *
   * @param algoTop the strategy the environment belongs to
   * @param definition the definition of an existing environment, or null to create one
   * @param simulation the existing environment, or null to create one
   */
  private openSimulationDialog(
    algoTop: AlgoTop,
    definition: SimulationTenantCreateDTO | null,
    simulation: SimulationTenantInfo | null
  ): void {
    forkJoin([
      this.portfolioService.getPortfoliosForTenantOrderByName(),
      this.gps.getEntityFormDefinition('SimulationTenantCreateDTO')
    ]).subscribe(([portfolios, formDefinition]) => {
      const cashAccounts: Cashaccount[] = [];
      for (const portfolio of portfolios) {
        if (portfolio.cashaccountList) {
          cashAccounts.push(...portfolio.cashaccountList);
        }
      }
      this.callbacks
        ?.handleEdit(
          loadAlgoSimulationCreateDynamicDialog,
          { cashAccounts, formDefinition, definition, simulation },
          algoTop,
          simulation ? 'EDIT_SIMULATION' : 'CREATE_SIMULATION'
        )
        ?.subscribe((result) => {
          if (result) {
            if (algoTop.idAlgoAssetclassSecurity != null) {
              this.expandedStrategyIds.add(algoTop.idAlgoAssetclassSecurity);
            }
            this.callbacks?.refreshTree();
          }
        });
    });
  }

  /**
   * Opens the start dialog of a historical replay and shows the replay panel of the environment once the run was
   * accepted. A panel that is already open learns about the start through the data changed service.
   *
   * @param typeNodeData the node data of the simulation environment, carrying the serialized environment
   */
  private handleStartReplay(typeNodeData: TypeNodeData): void {
    if (!typeNodeData.entityObject) return;
    const sim: SimulationTenantInfo = JSON.parse(typeNodeData.entityObject);
    if (sim.replayBlockedReason) {
      this.messageToastService.showMessage(InfoLevelType.WARNING, sim.replayBlockedReason);
      return;
    }
    AppHelper.confirmationDialog(this.translateService, this.confirmationService, 'SIMULATION_RUN_CONFIRM', () => {
      this.gps.getEntityFormDefinition('SimulationRunRequestDTO').subscribe((formDefinition) =>
        this.callbacks
          ?.handleEdit(loadAlgoSimulationRunStartDynamicDialog, { formDefinition }, sim, 'SIMULATION_RUN')
          ?.subscribe((result) => {
            if (result) {
              this.callbacks?.navigateToNode(typeNodeData);
            }
          })
      );
    });
  }

  private handleDeleteSimulation(treeNode: TreeNode, idSimTenant: number): void {
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'MSG_CONFIRM_DELETE_RECORD|SIMULATION_ENVIRONMENT',
      () => {
        this.tenantService.deleteSimulationTenant(idSimTenant).subscribe({
          next: () => {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_DELETE_RECORD', {
              i18nRecord: 'SIMULATION_ENVIRONMENT'
            });
            // Deleting the environment the session is in would leave the token naming a tenant that no longer exists,
            // and every following request would be refused. Return home instead of merely rebuilding the tree.
            if (sessionStorage.getItem(GlobalSessionNames.ID_TENANT) === idSimTenant.toString()) {
              this.switchToMainTenant();
            } else {
              this.callbacks?.refreshTree();
            }
          },
          error: (err) => console.error('Error deleting simulation:', err)
        });
      }
    );
  }

  private handleDeleteStrategy(treeNode: TreeNode, idAlgoAssetclassSecurity: number): void {
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'MSG_CONFIRM_DELETE_RECORD|STRATEGY',
      () => {
        this.algoTopService.deleteEntity(idAlgoAssetclassSecurity).subscribe({
          next: () => {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_DELETE_RECORD', {
              i18nRecord: 'STRATEGY'
            });
            const previous = this.getPreviousNode(treeNode);
            if (previous?.data) this.callbacks?.navigateToNode(previous.data);
            this.callbacks?.refreshTree();
          },
          error: (err) => console.error('Error deleting strategy:', err)
        });
      }
    );
  }

  private getPreviousNode(treeNode: TreeNode): TreeNode | null {
    return previousTreeNode(treeNode);
  }

  private setLangTrans(key: string | undefined, target: TreeNode, suffix: string = ''): void {
    if (key) this.translateService.get(key).subscribe((translated) => (target.label = translated + suffix));
  }

  private addMainRoute(suffix: string): string {
    return BaseSettings.MAINVIEW_KEY + '/' + suffix;
  }
}
