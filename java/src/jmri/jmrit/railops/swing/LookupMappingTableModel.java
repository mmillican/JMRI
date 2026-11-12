package jmri.jmrit.railops.swing;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.annotation.CheckForNull;
import javax.swing.table.AbstractTableModel;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.engine.LookupMapper;
import jmri.jmrit.railops.engine.LookupMappingService;

/**
 * One tab of the mapping window: a lookup kind's JMRI values, what each is mapped to, and the
 * user's choice.
 */
public class LookupMappingTableModel extends AbstractTableModel {

    public static final int VALUE_COLUMN = 0;
    public static final int USAGE_COLUMN = 1;
    public static final int CHOICE_COLUMN = 2;
    public static final int STATUS_COLUMN = 3;

    /** What a JMRI value should map to. */
    public static final class Choice {
        private final LookupMapper.Lookup _lookup;
        private final boolean _create;

        private Choice(@CheckForNull LookupMapper.Lookup lookup, boolean create) {
            _lookup = lookup;
            _create = create;
        }

        public static final Choice NONE = new Choice(null, false);
        public static final Choice CREATE = new Choice(null, true);

        public static Choice of(LookupMapper.Lookup lookup) {
            return new Choice(Objects.requireNonNull(lookup), false);
        }

        @CheckForNull
        public LookupMapper.Lookup getLookup() {
            return _lookup;
        }

        public boolean isCreate() {
            return _create;
        }

        public boolean isNone() {
            return _lookup == null && !_create;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Choice)) {
                return false;
            }
            Choice c = (Choice) o;
            return _create == c._create && Objects.equals(id(), c.id());
        }

        @Override
        public int hashCode() {
            return Objects.hash(_create, id());
        }

        private String id() {
            return _lookup == null ? null : _lookup.getId();
        }

        @Override
        public String toString() {
            if (_create) {
                return Bundle.getMessage("MappingCreate");
            }
            return _lookup == null ? Bundle.getMessage("MappingNone") : _lookup.getLabel();
        }
    }

    private final EntityType _type;
    private final List<LookupMapper.Row> _rows;
    private final List<Choice> _choices = new ArrayList<>();
    private final List<Choice> _options = new ArrayList<>();

    public LookupMappingTableModel(LookupMapper mapper, EntityType type) {
        _type = type;
        _rows = mapper.getRows(type);
        _options.add(Choice.NONE);
        _options.add(Choice.CREATE);
        for (LookupMapper.Lookup l : mapper.getLookups(type)) {
            _options.add(Choice.of(l));
        }
        for (LookupMapper.Row r : _rows) {
            _choices.add(initialChoice(r));
        }
    }

    private static Choice initialChoice(LookupMapper.Row r) {
        if (r.getMapped() != null) {
            return Choice.of(r.getMapped());
        }
        if (r.getProposed() != null) {
            return Choice.of(r.getProposed());
        }
        return Choice.NONE;
    }

    public EntityType getType() {
        return _type;
    }

    /**
     * @return the choices offered in the RailOps column: not mapped, create, then each lookup
     */
    public List<Choice> getOptions() {
        return List.copyOf(_options);
    }

    public LookupMapper.Row getRow(int row) {
        return _rows.get(row);
    }

    public Choice getChoice(int row) {
        return _choices.get(row);
    }

    public void setChoice(int row, Choice choice) {
        _choices.set(row, Objects.requireNonNull(choice));
        fireTableRowsUpdated(row, row);
    }

    /**
     * Choose "create" for every value in use that has no mapping and no choice yet.
     *
     * @return how many rows changed
     */
    public int createAllUnmatched() {
        int n = 0;
        for (int i = 0; i < _rows.size(); i++) {
            if (_rows.get(i).getUsage() > 0 && _rows.get(i).getMapped() == null && _choices.get(i).isNone()) {
                _choices.set(i, Choice.CREATE);
                n++;
            }
        }
        if (n > 0) {
            fireTableDataChanged();
        }
        return n;
    }

    /**
     * @return the changes the current choices make; empty when nothing changed
     */
    public List<LookupMappingService.Change> getChanges() {
        List<LookupMappingService.Change> changes = new ArrayList<>();
        for (int i = 0; i < _rows.size(); i++) {
            LookupMapper.Row r = _rows.get(i);
            Choice c = _choices.get(i);
            if (c.isCreate()) {
                changes.add(LookupMappingService.Change.create(r));
            } else if (c.isNone()) {
                if (r.getLink() != null) {
                    changes.add(LookupMappingService.Change.unmap(r));
                }
            } else if (r.getMapped() == null || !r.getMapped().getId().equals(c.getLookup().getId())) {
                changes.add(LookupMappingService.Change.map(r, c.getLookup().getId()));
            }
        }
        return changes;
    }

    /**
     * @return values in use that will still have no mapping after the current choices
     */
    public int countUnmappedAfterChanges() {
        int n = 0;
        for (int i = 0; i < _rows.size(); i++) {
            if (_rows.get(i).getUsage() > 0 && _choices.get(i).isNone()) {
                n++;
            }
        }
        return n;
    }

    @Override
    public int getRowCount() {
        return _rows.size();
    }

    @Override
    public int getColumnCount() {
        return 4;
    }

    @Override
    public String getColumnName(int column) {
        switch (column) {
            case VALUE_COLUMN:
                return Bundle.getMessage("MappingColumnJmri");
            case USAGE_COLUMN:
                return Bundle.getMessage("MappingColumnUsage");
            case CHOICE_COLUMN:
                return Bundle.getMessage("MappingColumnRailOps");
            default:
                return Bundle.getMessage("MappingColumnStatus");
        }
    }

    @Override
    public Class<?> getColumnClass(int column) {
        switch (column) {
            case USAGE_COLUMN:
                return Integer.class;
            case CHOICE_COLUMN:
                return Choice.class;
            default:
                return String.class;
        }
    }

    @Override
    public boolean isCellEditable(int row, int column) {
        return column == CHOICE_COLUMN;
    }

    @Override
    public Object getValueAt(int row, int column) {
        LookupMapper.Row r = _rows.get(row);
        switch (column) {
            case VALUE_COLUMN:
                return r.getJmriValue();
            case USAGE_COLUMN:
                return r.getUsage();
            case CHOICE_COLUMN:
                return _choices.get(row);
            default:
                return status(r, _choices.get(row));
        }
    }

    @Override
    public void setValueAt(Object value, int row, int column) {
        if (column == CHOICE_COLUMN && value instanceof Choice) {
            setChoice(row, (Choice) value);
        }
    }

    /**
     * @param row a model row
     * @return how the row's status is highlighted: pending changes stand out
     */
    ChangeRenderer.Highlight highlight(int row) {
        LookupMapper.Row r = _rows.get(row);
        Choice c = _choices.get(row);
        if (c.isCreate()) {
            return ChangeRenderer.Highlight.ADD;
        }
        if (c.isNone()) {
            return r.getLink() != null ? ChangeRenderer.Highlight.REMOVE
                    : r.getUsage() > 0 ? ChangeRenderer.Highlight.NONE : ChangeRenderer.Highlight.QUIET;
        }
        if (r.getMapped() != null && r.getMapped().getId().equals(c.getLookup().getId())) {
            return ChangeRenderer.Highlight.NONE;
        }
        if (!r.isLinkedToDeleted() && r.getProposed() != null && r.getProposed().getId().equals(c.getLookup().getId())) {
            return ChangeRenderer.Highlight.SUGGEST;
        }
        return ChangeRenderer.Highlight.CHANGE;
    }

    static String status(LookupMapper.Row r, Choice c) {
        if (c.isCreate()) {
            return Bundle.getMessage("MappingStatusCreate");
        }
        if (c.isNone()) {
            if (r.getLink() != null) {
                return Bundle.getMessage("MappingStatusUnlink");
            }
            if (r.isAmbiguous()) {
                return Bundle.getMessage("MappingStatusAmbiguous");
            }
            return Bundle.getMessage(r.getUsage() > 0 ? "MappingStatusNone" : "MappingStatusUnused");
        }
        if (r.getMapped() != null && r.getMapped().getId().equals(c.getLookup().getId())) {
            return Bundle.getMessage(r.isPrimary() ? "MappingStatusMappedPrimary" : "MappingStatusMapped");
        }
        if (r.isLinkedToDeleted()) {
            return Bundle.getMessage("MappingStatusRelinkDeleted");
        }
        if (r.getProposed() != null && r.getProposed().getId().equals(c.getLookup().getId())) {
            return Bundle.getMessage("MappingStatusProposed");
        }
        return Bundle.getMessage("MappingStatusChanged");
    }
}
