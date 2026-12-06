import { Injectable, inject, DestroyRef, signal } from '@angular/core';
import { ActivatedRoute, NavigationEnd, PRIMARY_OUTLET, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { TranslateHelper } from '../../helper/translate.helper';
import { filter } from 'rxjs/operators';
import { TabItem } from '../../types/tab.item';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { findTabByChildPath } from './tab.route.match';

/**
 * Returns the path of the tab host's child route in its own (primary) router outlet, with its URL segments joined by
 * '/'. Children in named outlets and the routes of other outlets in the URL are ignored.
 *
 * @param hostRoute - The activated route of the tab host
 * @returns The child path such as `depot` or `securityaccountsummary/5`, or null when the host has no primary child
 */
export function primaryChildPath(hostRoute: ActivatedRoute): string | null {
  const child = hostRoute.children.find((route) => route.outlet === PRIMARY_OUTLET);
  return child ? child.snapshot.url.map((segment) => segment.path).join('/') : null;
}

/**
 * Service for managing tab menu navigation and state tracking.
 * Provides automatic route tracking, translation, and navigation functionality for tab components.
 */
@Injectable()
export class TabMenuService {
  private router = inject(Router);
  private translateService = inject(TranslateService);

  /** Signal for tracking the currently active route. */
  private readonly activeRouteState = signal('');
  private readonly destroyRef = inject(DestroyRef);

  /** The currently active route for components to read. */
  readonly activeRoute = this.activeRouteState.asReadonly();

  /**
   * Initialize tabs with translation and router tracking.
   * Sets up route tracking and selects the default only after the tab host's navigation has completed without a child.
   *
   * @param tabs Array of tab items to initialize
   * @param defaultRoute The default route to navigate to
   * @param activatedRoute The activated route for relative navigation
   * @returns The translated tab items array
   */
  initializeTabs(tabs: TabItem[], defaultRoute: string, activatedRoute: ActivatedRoute): TabItem[] {
    // Translate the tab labels
    TranslateHelper.translateMenuItems(tabs, this.translateService);
    // Set initial active route
    this.activeRouteState.set(defaultRoute);
    // A redirect during activation can cancel a newer tree selection. Wait until this host is committed first.
    this.router.events
      .pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(() => {
        this.synchronizeRoute(tabs, defaultRoute, activatedRoute);
      });
    // A tab component can also be created inside a route that has already completed navigation.
    if (!this.router.currentNavigation()) this.synchronizeRoute(tabs, defaultRoute, activatedRoute);
    return tabs;
  }

  /** Leaves an explicit child URL intact and ignores a host that is no longer in the active router tree. */
  private synchronizeRoute(tabs: TabItem[], defaultRoute: string, activatedRoute: ActivatedRoute): void {
    const containsHost = (route: ActivatedRoute): boolean =>
      route === activatedRoute || route.children.some(containsHost);
    if (!containsHost(this.router.routerState.root)) return;
    const childPath = primaryChildPath(activatedRoute);
    if (childPath !== null) this.updateActiveRoute(tabs, childPath);
    else this.navigateTo(defaultRoute, activatedRoute);
  }

  /**
   * Navigate to a specific route and update the active route state.
   *
   * @param route The route to navigate to
   * @param activatedRoute The activated route for relative navigation
   */
  navigateTo(route: string, activatedRoute: ActivatedRoute): void {
    this.activeRouteState.set(route);
    this.router.navigate([route], { relativeTo: activatedRoute });
  }

  /**
   * Update the active route from the host's primary child route. The whole URL is not searched, because an auxiliary
   * outlet can contain the route key of another tab.
   *
   * @param tabs Array of available tabs
   * @param childPath The path of the host's primary child route
   */
  private updateActiveRoute(tabs: TabItem[], childPath: string): void {
    const matchingTab = findTabByChildPath(tabs, childPath);
    if (matchingTab) {
      this.activeRouteState.set(matchingTab.route);
    }
  }

  /**
   * Get the current active route value.
   *
   * @returns The currently active route string
   */
  getCurrentActiveRoute(): string {
    return this.activeRoute();
  }
}
