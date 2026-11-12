package jmri.jmrit.railops.api;

import java.util.Collections;
import java.util.List;

import javax.annotation.CheckForNull;

/**
 * One page of a list endpoint, with the {@code X-Pagination-*} headers.
 *
 * @param <T> the item type
 */
public final class Page<T> {

    private final List<T> _items;
    private final Integer _pageCount;
    private final Integer _pageSize;
    private final Integer _totalCount;

    public Page(List<T> items, @CheckForNull Integer pageCount, @CheckForNull Integer pageSize,
            @CheckForNull Integer totalCount) {
        _items = Collections.unmodifiableList(items);
        _pageCount = pageCount;
        _pageSize = pageSize;
        _totalCount = totalCount;
    }

    public List<T> getItems() {
        return _items;
    }

    /**
     * @return {@code X-Pagination-PageCount}, or null if the server did not send it
     */
    @CheckForNull
    public Integer getPageCount() {
        return _pageCount;
    }

    @CheckForNull
    public Integer getPageSize() {
        return _pageSize;
    }

    @CheckForNull
    public Integer getTotalCount() {
        return _totalCount;
    }

    /**
     * @param page          this page's 1-based number
     * @param requestedSize the page size that was asked for
     * @return true if another page should be requested
     */
    public boolean hasNext(int page, int requestedSize) {
        if (_items.isEmpty()) {
            return false;
        }
        if (_pageCount != null) {
            return page < _pageCount;
        }
        return _items.size() >= requestedSize;
    }
}
