package org.example.gtfsynq.ui.data;

/// Loads one page of rows for a table view.
///
/// @param <T> the row type
/// @param <K> the query shape the backend understands; the grid maps each fetch onto a key of
///     this type
@FunctionalInterface
public interface PageLoader<T, K> {

    PagedResult<T> load(K key);
}
