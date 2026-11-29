package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.icons.FlatSearchIcon;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * Pick mods for a new game: a searchable list of installed mods with checkboxes, saved mod sets, and a live summary
 * of what the resolver adds and what's wrong. Returns the chosen ids in list order, or null when cancelled.
 */
final class ModPicker {
    private ModPicker() {}

    static final String GAME_LIST = "The game's own mod list";
    static final String LAST = "Last used";

    /** Presets from the game's Mods screen show up in the mod set list as "In game: name". */
    static final String GAME_PRESET = "In game: ";

    static List<String> pick(Component parent, ModCatalog catalog, List<String> initial, List<String> gameList,
                             ModPresets.Result presets, Set<String> favorites, String title) {
        List<String> result = new ArrayList<>();
        boolean[] ok = {false};
        JDialog d = new JDialog(javax.swing.SwingUtilities.getWindowAncestor(parent), title, JDialog.ModalityType.APPLICATION_MODAL);
        d.setIconImages(Theme.icons());
        View v = view(catalog, initial, gameList, presets, favorites);
        v.launch().addActionListener(e -> {
            result.addAll(v.chosen());
            ok[0] = true;
            d.dispose();
        });
        v.cancel().addActionListener(e -> d.dispose());
        d.setContentPane(v.root());
        d.getRootPane().setDefaultButton(v.launch());
        d.setSize(new Dimension(1120, 720));
        d.setLocationRelativeTo(parent);
        d.setVisible(true);
        return ok[0] ? result : null;
    }

    /** The picker's content; separate so the UI preview can paint it without a window. */
    record View(JComponent root, JButton launch, JButton cancel, Set<String> chosen) {}

    static View view(ModCatalog catalog, List<String> initial, List<String> gameList, ModPresets.Result presets,
                     Set<String> favorites) {
        List<InstalledMod> mods = new ArrayList<>(catalog.sortedByName().values());
        Set<String> chosen = new LinkedHashSet<>(initial);

        AbstractTableModel model = new AbstractTableModel() {
            final String[] cols = {"", "Mod", "Id", "From"};

            @Override public int getRowCount() { return mods.size(); }
            @Override public int getColumnCount() { return 4; }
            @Override public String getColumnName(int c) { return cols[c]; }
            @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
            @Override public boolean isCellEditable(int r, int c) { return c == 0; }

            @Override
            public Object getValueAt(int r, int c) {
                InstalledMod m = mods.get(r);
                return switch (c) {
                    case 0 -> chosen.contains(m.id());
                    case 1 -> m.displayName();
                    case 2 -> m.id();
                    default -> m.source() == InstalledMod.Source.WORKSHOP ? "Workshop " + m.workshopId() : m.source() == InstalledMod.Source.UPLOAD ? "Upload" : "Local";
                };
            }

            @Override
            public void setValueAt(Object v, int r, int c) {
                if (Boolean.TRUE.equals(v)) chosen.add(mods.get(r).id());
                else chosen.remove(mods.get(r).id());
                fireTableCellUpdated(r, c);
            }
        };
        JTable table = new JTable(model);
        table.setRowHeight(36);
        Widgets.hoverRows(table);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.getColumnModel().getColumn(0).setMaxWidth(36);
        table.getColumnModel().getColumn(1).setPreferredWidth(320);
        table.getColumnModel().getColumn(2).setPreferredWidth(220);
        table.getColumnModel().getColumn(3).setPreferredWidth(150);
        // rows: Selection when selected, Raised under the mouse; the name with its icon (and a star for favorites)
        DefaultTableCellRenderer nameCell = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(t, v, sel, false, row, col);
                InstalledMod m = mods.get(t.convertRowIndexToModel(row));
                setIcon(ModImages.icon(m, m.displayName(), 24, table::repaint));
                setIconTextGap(10);
                setText(favorites.contains(m.id()) ? "<html>" + HomeWindow.esc(m.displayName()) + "&nbsp;&nbsp;<span style='color:"
                    + Theme.hex(Theme.HAZARD) + "'>★</span></html>" : "<html>" + HomeWindow.esc(m.displayName()) + "</html>");
                setForeground(Theme.BONE);
                setBackground(Widgets.rowBackground(t, row, sel));
                return this;
            }
        };
        DefaultTableCellRenderer muted = new DefaultTableCellRenderer() {
            { putClientProperty("html.disable", Boolean.TRUE); } // ids come from mod.info

            @Override
            public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(t, v, sel, false, row, col);
                setForeground(Theme.MUTED);
                setBackground(Widgets.rowBackground(t, row, sel));
                return this;
            }
        };
        table.getColumnModel().getColumn(1).setCellRenderer(nameCell);
        table.getColumnModel().getColumn(2).setCellRenderer(muted);
        table.getColumnModel().getColumn(3).setCellRenderer(muted);
        // the check box column follows the same row colors
        javax.swing.table.TableCellRenderer checks = table.getDefaultRenderer(Boolean.class);
        table.getColumnModel().getColumn(0).setCellRenderer((t, v, sel, focus, row, col) -> {
            Component c = checks.getTableCellRendererComponent(t, v, sel, false, row, col);
            c.setBackground(Widgets.rowBackground(t, row, sel));
            if (c instanceof JComponent jc) jc.setOpaque(true);
            return c;
        });
        TableRowSorter<AbstractTableModel> sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);

        // an HTML editor pane, not a label: it wraps long problem lines to the box width
        JEditorPane summary = new JEditorPane("text/html", "");
        summary.setEditable(false);
        summary.setOpaque(true);
        summary.setBackground(Theme.SURFACE);
        summary.setForeground(Theme.BONE);
        summary.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
        summary.setFont(Theme.font(null, java.awt.Font.PLAIN, 13f));
        summary.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        Resolver.Resolution[] last = new Resolver.Resolution[1];
        Runnable refresh = () -> {
            last[0] = catalog.resolve(new ArrayList<>(chosen));
            summary.setText(describeHtml(last[0], chosen));
        };
        model.addTableModelListener(e -> refresh.run());

        // the selected mod, as the game's Mods panel shows it (with its problems when it's chosen)
        ModDetailPanel detail = new ModDetailPanel(() -> favorites, null);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || table.getSelectedRow() < 0) return;
            InstalledMod m = mods.get(table.convertRowIndexToModel(table.getSelectedRow()));
            Resolver.Entry entry = null;
            if (chosen.contains(m.id()) && last[0] != null) {
                for (Resolver.Entry en : last[0].entries()) if (en.id().equals(m.id())) entry = en;
            }
            detail.show(m.id(), entry, catalog.installed());
        });

        JTextField search = new JTextField(22);
        search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Search mods");
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON, new FlatSearchIcon());
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        search.setMaximumSize(search.getPreferredSize());
        search.getDocument().addDocumentListener(new DocumentListener() {
            void f() {
                String q = search.getText().trim();
                sorter.setRowFilter(q.isEmpty() ? null : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(q), 1, 2));
            }
            @Override public void insertUpdate(DocumentEvent e) { f(); }
            @Override public void removeUpdate(DocumentEvent e) { f(); }
            @Override public void changedUpdate(DocumentEvent e) { f(); }
        });

        JComboBox<String> sets = new JComboBox<>();
        sets.addItem(LAST);
        sets.addItem(GAME_LIST);
        for (ModPresets.Preset p : presets.presets()) sets.addItem(GAME_PRESET + p.name());
        for (String s : catalog.modSets()) sets.addItem(s);
        sets.setMaximumSize(new Dimension(300, sets.getPreferredSize().height));
        sets.addActionListener(e -> {
            String s = (String) sets.getSelectedItem();
            List<String> ids = GAME_LIST.equals(s) ? gameList : LAST.equals(s) ? catalog.loadModSet(ModCatalog.LAST_SET)
                : s != null && s.startsWith(GAME_PRESET) && presets.preset(s.substring(GAME_PRESET.length())) != null
                    ? presets.preset(s.substring(GAME_PRESET.length())).mods()
                    : catalog.loadModSet(s);
            chosen.clear();
            if (ids != null) chosen.addAll(ids);
            model.fireTableDataChanged();
        });
        JPanel root = Theme.fill(new JPanel(new BorderLayout(0, 12)), Theme.INK);
        JButton save = Theme.secondary(new JButton("Save set as..."));
        save.addActionListener(e -> {
            String name = JOptionPane.showInputDialog(root, "Name for this mod set:");
            if (name == null || name.isBlank()) return;
            try {
                catalog.saveModSet(name, new ArrayList<>(chosen));
                String safe = ModCatalog.safeName(name);
                sets.addItem(safe);
                sets.setSelectedItem(safe);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(root, "Couldn't save the set: " + ex.getMessage());
            }
        });

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.X_AXIS));
        JLabel setLabel = new JLabel("MOD SET");
        setLabel.setFont(Theme.overline(setLabel));
        setLabel.setForeground(Theme.MUTED);
        top.add(setLabel);
        top.add(Box.createHorizontalStrut(10));
        top.add(sets);
        top.add(Box.createHorizontalStrut(8));
        top.add(save);
        top.add(Box.createHorizontalGlue());
        top.add(search);

        JButton launch = Theme.primary(new JButton("Launch"));
        JButton cancel = Theme.secondary(new JButton("Cancel"));
        JScrollPane summaryScroll = new JScrollPane(summary, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        summaryScroll.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        summaryScroll.setPreferredSize(new Dimension(10, 128));
        JPanel bb = new JPanel();
        bb.setOpaque(false);
        bb.setLayout(new BoxLayout(bb, BoxLayout.X_AXIS));
        bb.add(Box.createHorizontalGlue());
        bb.add(cancel);
        bb.add(Box.createHorizontalStrut(8));
        bb.add(launch);
        JPanel bottom = new JPanel(new BorderLayout(0, 12));
        bottom.setOpaque(false);
        bottom.add(summaryScroll, BorderLayout.CENTER);
        bottom.add(bb, BorderLayout.SOUTH);

        JScrollPane tableScroll = new JScrollPane(table);
        tableScroll.setColumnHeaderView(table.getTableHeader()); // JTable does this itself only once it's in a window
        tableScroll.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        root.add(top, BorderLayout.NORTH);
        JPanel detailBox = new JPanel(new BorderLayout());
        detailBox.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        detailBox.add(detail, BorderLayout.CENTER);
        javax.swing.JSplitPane split = new javax.swing.JSplitPane(javax.swing.JSplitPane.HORIZONTAL_SPLIT, tableScroll, detailBox);
        split.setResizeWeight(1);
        split.setDividerSize(12);
        split.setBorder(BorderFactory.createEmptyBorder());
        detailBox.setPreferredSize(new Dimension(380, 10));
        root.add(split, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);
        refresh.run();
        return new View(root, launch, cancel, chosen);
    }

    /** The resolver's view of a selection, in plain words. */
    static String describe(Resolver.Resolution r, Set<String> chosen) {
        StringBuilder sb = new StringBuilder();
        sb.append(chosen.size()).append(chosen.size() == 1 ? " mod chosen" : " mods chosen");
        List<String> added = new ArrayList<>();
        for (Resolver.Entry e : r.entries()) if (e.addedFor() != null && e.mod() != null) added.add(e.id() + " (required by " + e.addedFor() + ")");
        if (!added.isEmpty()) sb.append("; also enables ").append(String.join(", ", added));
        sb.append(".\n");
        if (r.problems().isEmpty()) sb.append("No problems found.");
        for (Resolver.Problem p : r.problems()) {
            sb.append(p.severity() == Resolver.Severity.ERROR ? "✖ " : "⚠ ").append(p.message()).append("\n");
        }
        return sb.toString();
    }

    /** {@link #describe} in the palette: the count in bold, added mods muted, ✖ Blood, ⚠ Hazard, ✔ Moss. */
    static String describeHtml(Resolver.Resolution r, Set<String> chosen) {
        StringBuilder sb = new StringBuilder("<html><b>").append(chosen.size()).append(chosen.size() == 1 ? " mod chosen" : " mods chosen").append("</b>");
        List<String> added = new ArrayList<>();
        for (Resolver.Entry e : r.entries()) if (e.addedFor() != null && e.mod() != null) added.add(e.id() + " (required by " + e.addedFor() + ")");
        if (!added.isEmpty()) {
            sb.append("<span style='color:").append(Theme.hex(Theme.MUTED)).append("'>&nbsp;&nbsp;·&nbsp;&nbsp;also enables ")
                .append(HomeWindow.esc(String.join(", ", added))).append("</span>");
        }
        sb.append("<br>");
        if (r.problems().isEmpty()) {
            sb.append("<span style='color:").append(Theme.hex(Theme.MOSS)).append("'>✔&nbsp; No problems found.</span>");
        }
        for (Resolver.Problem p : r.problems()) {
            boolean error = p.severity() == Resolver.Severity.ERROR;
            sb.append("<span style='color:").append(Theme.hex(error ? Theme.BLOOD : Theme.HAZARD)).append("'>")
                .append(error ? "✖" : "⚠").append("</span>&nbsp; ").append(HomeWindow.esc(p.message())).append("<br>");
        }
        return sb.append("</html>").toString();
    }
}
