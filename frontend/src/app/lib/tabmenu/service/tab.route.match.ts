import type { TabItem } from '../../types/tab.item';

/**
 * Finds the tab that owns the given path of the tab host's primary child route.
 *
 * The path must come from the router tree, not from the whole URL: an auxiliary outlet such as
 * `(mainbottom:chartgeneralpurpose/portfoliotranscost)` can carry the route key of another tab, and a substring
 * search over the URL would select that tab although its view is not shown.
 *
 * A tab matches when the child path equals its route or continues it with further segments, as in
 * `securityaccountsummary/5` for the tab route `securityaccountsummary`. A route key that is only a prefix of a
 * segment, such as `depot` for `depotcash`, does not match. The longest matching route wins.
 *
 * @param tabs - The tabs of the tab host
 * @param childPath - The URL segments of the host's primary child route joined with '/', or null without a child
 * @returns The matching tab, or undefined when no tab owns the path
 */
export function findTabByChildPath(tabs: readonly TabItem[], childPath: string | null): TabItem | undefined {
  if (!childPath) {
    return undefined;
  }
  return tabs
    .filter((tab) => childPath === tab.route || childPath.startsWith(tab.route + '/'))
    .sort((a, b) => b.route.length - a.route.length)[0];
}
