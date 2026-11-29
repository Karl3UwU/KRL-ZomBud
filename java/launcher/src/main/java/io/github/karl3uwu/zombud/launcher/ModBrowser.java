package io.github.karl3uwu.zombud.launcher;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.icons.FlatSearchIcon;

import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.Resolver;

/**
 * A list of mods with their icons and a search box, and the selected mod's details beside it ({@link ModDetailPanel}).
 * Used for a mod pack, a save, a server and the whole library.
 */
final class ModBrowser extends JPanel {
    /** A row: the mod id, the installed mod (null = not installed), its place in the current list (null in the library). */
    record Item(String id, InstalledMod mod, Resolver.Entry entry) {
        String name() {
            return mod != null ? mod.displayName() : id;
        }
    }

    private final Supplier<Set<String>> favorites;
    private final DefaultListModel<Item> model = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(model);
    private final JTextField search = new JTextField();
    private final JCheckBox favoritesOnly = new JCheckBox("Favorites only");
    private final JLabel count = new JLabel();
    private final ModDetailPanel detail;
    private final JSplitPane split;
    private List<Item> all = List.of();
    private Map<String, InstalledMod> installed = Map.of();

    /** {@code favorites}: mods starred in the game's Mods screen, asked each time ({@code showFavoritesFilter} adds a filter). */
    ModBrowser(Supplier<Set<String>> favorites, boolean showFavoritesFilter) {
        super(new BorderLayout());
        this.favorites = favorites;
        setOpaque(false);
        detail = new ModDetailPanel(favorites, this::select);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Renderer());
        list.setFixedCellHeight(52);
        Widgets.hoverRows(list);
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                Item it = list.getSelectedValue();
                if (it != null) detail.show(it.id(), it.entry(), installed);
            }
        });

        search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Search mods");
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON, new FlatSearchIcon());
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { filter(); }
            @Override public void removeUpdate(DocumentEvent e) { filter(); }
            @Override public void changedUpdate(DocumentEvent e) { filter(); }
        });
        favoritesOnly.setOpaque(false);
        favoritesOnly.setForeground(Theme.MUTED);
        favoritesOnly.addActionListener(e -> filter());
        count.setForeground(Theme.MUTED);
        count.setFont(Theme.font(count, Font.PLAIN, 12f));

        JPanel tools = new JPanel();
        tools.setOpaque(false);
        tools.setLayout(new BoxLayout(tools, BoxLayout.Y_AXIS));
        search.setAlignmentX(Component.LEFT_ALIGNMENT);
        tools.add(search);
        tools.add(Box.createVerticalStrut(8));
        JPanel line = new JPanel(new BorderLayout());
        line.setOpaque(false);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        line.add(count, BorderLayout.WEST);
        if (showFavoritesFilter) line.add(favoritesOnly, BorderLayout.EAST);
        tools.add(line);
        tools.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));

        JScrollPane listScroll = new JScrollPane(list);
        listScroll.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        JPanel left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(tools, BorderLayout.NORTH);
        left.add(listScroll, BorderLayout.CENTER);

        JPanel right = new JPanel(new BorderLayout());
        right.setOpaque(false);
        right.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        right.add(detail, BorderLayout.CENTER);

        split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setDividerSize(12);
        split.setResizeWeight(0);
        split.setDividerLocation(360);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setOpaque(false);
        add(split, BorderLayout.CENTER);
    }

    void setItems(List<Item> items, Map<String, InstalledMod> installed) {
        this.all = List.copyOf(items);
        this.installed = installed;
        filter();
        if (!model.isEmpty()) list.setSelectedIndex(0);
        else detail.show(null, null, installed);
    }

    /** Shows mod {@code id}: selects it in the list when it's there, else shows it alone (library details). */
    void select(String id) {
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).id().equals(id)) {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
                return;
            }
        }
        list.clearSelection();
        detail.show(id, null, installed);
    }

    Item selected() {
        return list.getSelectedValue();
    }

    JList<Item> modList() {
        return list;
    }

    JSplitPane split() {
        return split;
    }

    private void filter() {
        String q = search.getText().trim().toLowerCase(Locale.ROOT);
        Item keep = list.getSelectedValue();
        List<Item> shown = new ArrayList<>();
        for (Item it : all) {
            if (favoritesOnly.isSelected() && !favorites.get().contains(it.id())) continue;
            if (!q.isEmpty() && !it.name().toLowerCase(Locale.ROOT).contains(q) && !it.id().toLowerCase(Locale.ROOT).contains(q)) continue;
            shown.add(it);
        }
        model.clear();
        model.addAll(shown);
        count.setText(shown.size() == all.size() ? all.size() + (all.size() == 1 ? " mod" : " mods")
            : shown.size() + " of " + all.size() + " mods");
        if (keep != null) {
            int i = shown.indexOf(keep);
            if (i >= 0) list.setSelectedIndex(i);
        }
    }

    /** Icon, name, and a second line: its first problem in Hazard or Blood, else id and source; a star for favorites. */
    private final class Renderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
            super.getListCellRendererComponent(l, "", index, sel, false);
            Item it = (Item) value;
            setIcon(ModImages.icon(it.mod(), it.name(), 36, list::repaint));
            setIconTextGap(12);
            setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
            setBackground(Widgets.rowBackground(list, index, sel));
            setForeground(Theme.BONE);
            String second;
            Color secondColor = Theme.MUTED;
            Resolver.Entry e = it.entry();
            if (it.mod() == null) {
                second = "not installed";
                secondColor = Theme.BLOOD;
            } else if (e != null && !e.problems().isEmpty()) {
                second = e.problems().get(0).kind().label;
                secondColor = e.worst() == Resolver.Severity.ERROR ? Theme.BLOOD : Theme.HAZARD;
            } else if (e != null && e.addedFor() != null) {
                second = "added: required by " + e.addedFor();
            } else {
                second = it.id() + (it.mod().workshopId() != null ? "   ·   Workshop" : "   ·   local");
            }
            String star = favorites.get().contains(it.id())
                ? "&nbsp;&nbsp;<span style='color:" + Theme.hex(Theme.HAZARD) + "'>★</span>" : "";
            setText("<html><b>" + HomeWindow.esc(it.name()) + "</b>" + star + "<br><span style='font-size:smaller;color:"
                + Theme.hex(secondColor) + "'>" + HomeWindow.esc(second) + "</span></html>");
            return this;
        }
    }
}
