import { StickyStyler } from '@angular/cdk/table';

/**
 * Workaround for a memory leak in the table of Angular CDK 18.
 *
 * On every render, StickyStyler queues all rows for a later replay of sticky
 * columns. That queue is only flushed when a sticky cell resizes, so a table
 * without sticky columns keeps every row it ever rendered in memory, for as long
 * as the table is open.
 *
 * Remove this when upgrading to Angular 22, which only queues rows of tables that
 * have sticky columns (and no longer exports StickyStyler).
 */
const updateStickyColumns = StickyStyler.prototype.updateStickyColumns;

StickyStyler.prototype.updateStickyColumns = function (
  this: StickyStyler,
  rows: HTMLElement[],
  stickyStartStates: boolean[],
  stickyEndStates: boolean[],
  recalculateCellWidths = true,
  replay = true,
) {
  const hasStickyColumns = stickyStartStates.some(x => x) || stickyEndStates.some(x => x);
  updateStickyColumns.call(this, rows, stickyStartStates, stickyEndStates,
    recalculateCellWidths, replay && hasStickyColumns);
};
