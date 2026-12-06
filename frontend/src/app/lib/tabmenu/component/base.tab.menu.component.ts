import { ChangeDetectorRef, Directive, inject, OnDestroy, OnInit } from '@angular/core';
import { ActivatedRoute, NavigationEnd, Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { TranslateHelper } from '../../helper/translate.helper';
import { Subscription } from 'rxjs';
import { filter } from 'rxjs/operators';
import { TabItem } from '../../types/tab.item';
import { primaryChildPath } from '../service/tab.menu.service';
import { findTabByChildPath } from '../service/tab.route.match';

/**
 * Abstract base class for tab menu components using p-tabs
 * Provides common functionality for tab management, routing, and translation
 *
 * Usage:
 * 1. Extend this class in your tab menu component
 * 2. Add @Component decorator with template to your derived class
 * 3. Implement the abstract methods: initializeTabs() and getDefaultRoute()
 * 4. Override navigateTo() or navigateToDefault() if custom behavior is needed
 *
 * Template to use in derived components:
 * ```html
 * <div class="card">
 *   <p-tabs [value]="activeRoute">
 *     <p-tablist>
 *       @for (tab of tabs; track tab.route) {
 *         <p-tab [value]="tab.route" (click)="navigateTo(tab.route)">
 *           <span>{{ tab.label | translate }}</span>
 *         </p-tab>
 *       }
 *     </p-tablist>
 *   </p-tabs>
 *   <router-outlet></router-outlet>
 * </div>
 * ```
 */
@Directive()
export abstract class BaseTabMenuComponent implements OnInit, OnDestroy {
  protected router: Router = inject(Router);
  protected activatedRoute: ActivatedRoute = inject(ActivatedRoute);
  protected translateService: TranslateService = inject(TranslateService);

  // Public properties accessible by derived classes
  tabs: TabItem[] = [];
  activeRoute: string = '';

  // Private subscription for cleanup
  private routerSubscription?: Subscription;

  private readonly changeDetectorRef = inject(ChangeDetectorRef);

  constructor() {}

  ngOnInit(): void {
    // Initialize tabs from derived class
    this.tabs = this.initializeTabs();
    this.activeRoute = this.getDefaultRoute();

    // Translate the tab labels
    TranslateHelper.translateMenuItems(this.tabs, this.translateService);

    // Subscribe to router events to track active route
    this.routerSubscription = this.router.events
      .pipe(filter((event) => event instanceof NavigationEnd))
      .subscribe((event: NavigationEnd) => {
        this.updateActiveRoute();
        // A navigation is no event of this template; an OnPush subclass shows the new tab only when marked
        this.changeDetectorRef.markForCheck();
      });

    // Navigate to default route
    this.navigateToDefault();
  }

  ngOnDestroy(): void {
    if (this.routerSubscription) {
      this.routerSubscription.unsubscribe();
    }
  }

  /**
   * Update the active route from this host's primary child route. The whole URL is not searched, because an
   * auxiliary outlet can contain the route key of another tab.
   */
  private updateActiveRoute(): void {
    const matchingTab = findTabByChildPath(this.tabs, primaryChildPath(this.activatedRoute));

    if (matchingTab) {
      this.activeRoute = matchingTab.route;
    } else {
      // Fallback to default route
      this.activeRoute = this.getDefaultRoute();
    }
  }

  /**
   * Navigate to the specified route
   * Can be overridden by derived classes for custom navigation behavior
   * @param route - The route key to navigate to
   */
  navigateTo(route: string): void {
    this.activeRoute = route;

    this.router.navigate([route], {
      relativeTo: this.activatedRoute
    });
  }

  /**
   * Navigate to the default route
   * Can be overridden by derived classes for custom behavior
   * (e.g., WatchlistTabMenuComponent overrides this to wait for watchlist data)
   */
  protected navigateToDefault(): void {
    this.navigateTo(this.getDefaultRoute());
  }

  // Abstract methods - must be implemented by derived classes

  /**
   * Initialize the tabs for this specific component
   * Each derived class must define its own tab configuration
   * @returns Array of TabItem objects defining the tabs
   */
  protected abstract initializeTabs(): TabItem[];

  /**
   * Get the default route for this component
   * Each derived class must define which tab should be active by default
   * @returns The default route string
   */
  protected abstract getDefaultRoute(): string;
}
