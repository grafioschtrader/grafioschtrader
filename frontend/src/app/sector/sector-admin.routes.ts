import { inject } from '@angular/core';
import { Routes } from '@angular/router';
import { BaseSettings } from '../lib/base.settings';
import { GlobalparameterService } from '../lib/services/globalparameter.service';
import { adminGuard } from '../lib/services/guards.definition';
import { AppSettings } from '../shared/app.settings';

/** The tab order also determines the initial view when the administrator selects Look-through. */
export const SECTOR_ADMIN_TABS = [
  {
    route: AppSettings.SECTOR_MAPPING_KEY,
    label: 'SECTOR_MAPPING',
    loadComponent: () => import('./component/sector-mapping-table.component').then((m) => m.SectorMappingTableComponent)
  },
  {
    route: AppSettings.SECTOR_CONFLICT_KEY,
    label: 'SECTOR_CONFLICT',
    loadComponent: () =>
      import('./component/sector-conflict-table.component').then((m) => m.SectorConflictTableComponent)
  },
  {
    route: AppSettings.SECTOR_COMPANY_KEY,
    label: 'SECTOR_COMPANY_KEYS',
    loadComponent: () => import('./component/sector-company.component').then((m) => m.SectorCompanyComponent)
  },
  {
    route: AppSettings.SECTOR_REPLICATION_KEY,
    label: 'SECTOR_REPLICATION_CANDIDATES',
    loadComponent: () =>
      import('./component/sector-replication-table.component').then((m) => m.SectorReplicationTableComponent)
  },
  {
    route: AppSettings.SECTOR_MARKET_CLASS_KEY,
    label: 'MARKET_CLASSES',
    loadComponent: () =>
      import('./component/sector-market-class-table.component').then((m) => m.SectorMarketClassTableComponent)
  }
];

/** A separate tab host keeps the general administration menu out of the look-through view. */
export const SECTOR_ADMIN_ROUTES: Routes = [
  {
    path: AppSettings.LOOK_THROUGH_ADMIN_KEY,
    loadComponent: () =>
      import('./component/sector-admin-tabmenu.component').then((m) => m.SectorAdminTabMenuComponent),
    canActivate: [adminGuard, () => inject(GlobalparameterService).useSector()],
    canActivateChild: [adminGuard],
    children: SECTOR_ADMIN_TABS.map(({ route, loadComponent }) => ({ path: route, loadComponent }))
  },
  // Keep bookmarks to the former tabs directly under Admin only working.
  ...SECTOR_ADMIN_TABS.map(({ route }) => ({
    path: BaseSettings.ADMIN_ONLY_KEY + '/' + route,
    redirectTo: AppSettings.LOOK_THROUGH_ADMIN_KEY + '/' + route,
    pathMatch: 'full' as const
  }))
];
