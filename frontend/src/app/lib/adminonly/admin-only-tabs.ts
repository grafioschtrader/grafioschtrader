import { InjectionToken } from '@angular/core';
import { TabItem } from '../types/tab.item';

export type AdminOnlyTab = TabItem & { order: number };

/** Host applications provide extra tabs with multi: true and register the matching child routes. */
export const ADMIN_ONLY_TABS = new InjectionToken<readonly (AdminOnlyTab | AdminOnlyTab[])[]>('ADMIN_ONLY_TABS');
