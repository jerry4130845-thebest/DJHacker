package com.djhacker.ui;

import com.djhacker.core.ReportBook;
import com.djhacker.core.ScopeKey;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Headless list-page contract; C chooses public widget APIs after reading exact local sources. */
public interface ReportsScreen {
    record Query(Optional<ScopeKey> scope, String search, int page, int pageSize) {}
    record ClearConfirmation(ScopeKey fixedScope) {}
    record Row(Optional<UUID> uuid, String name, String reportedAt, boolean pending) {}
    record Page(List<ScopeKey> scopes, List<Row> rows, int page, int totalPages) {
        public Page { scopes = List.copyOf(scopes); rows = List.copyOf(rows); }
    }
    Page query(ReportBook.Snapshot snapshot, Query query);
    ClearConfirmation confirmClear(ScopeKey selectedScope);
    void clearConfirmed(ClearConfirmation confirmation);
    static Page select(ReportBook.Snapshot snapshot, Query query) {
        java.util.LinkedHashSet<ScopeKey> scopes = new java.util.LinkedHashSet<>(snapshot.scopes().keySet());
        query.scope().ifPresent(scopes::add);
        ScopeKey selected = query.scope().orElseGet(() -> scopes.stream().findFirst().orElse(null));
        java.util.ArrayList<Row> rows = new java.util.ArrayList<>();
        var entries = snapshot.scopes().get(selected);
        String search = query.search().toLowerCase(java.util.Locale.ROOT);
        if (entries != null) {
            entries.reports().forEach(r -> { if ((r.name() + " " + r.uuid()).toLowerCase(java.util.Locale.ROOT).contains(search))
                rows.add(new Row(Optional.of(r.uuid()), r.name(), r.reportedAt().toString(), false)); });
            entries.pending().forEach(r -> { if (r.pendingName().toLowerCase(java.util.Locale.ROOT).contains(search))
                rows.add(new Row(Optional.empty(), r.pendingName(), r.reportedAt().toString(), true)); });
        }
        int size = Math.max(1, query.pageSize()), total = Math.max(1, (rows.size() + size - 1) / size);
        int page = Math.max(0, Math.min(total - 1, query.page())), from = page * size;
        return new Page(List.copyOf(scopes), rows.subList(Math.min(from, rows.size()), Math.min(from + size, rows.size())), page, total);
    }
    /** Actual screen uses pagination so the lowest supported vanilla GUI height remains usable. */
    final class Roster extends net.minecraft.client.gui.screens.Screen {
        private final net.minecraft.client.gui.screens.Screen parent;
        private final com.djhacker.client.ClientRuntime runtime;
        private Optional<ScopeKey> selected;
        private String search = "";
        private int page, left, span;
        private Page shown;
        private long shownRevision = -1;
        private net.minecraft.client.gui.components.EditBox searchBox;
        private boolean restoreSearchFocus = true;
        public Roster(net.minecraft.client.gui.screens.Screen parent, com.djhacker.client.ClientRuntime runtime) {
            super(t("djhacker.screen.reports")); this.parent = parent; this.runtime = runtime; selected = runtime.currentScope();
        }
        private static net.minecraft.network.chat.Component t(String key, Object... args) { return net.minecraft.network.chat.Component.translatable(key, args); }
        private net.minecraft.client.gui.components.Button button(net.minecraft.network.chat.Component caption, int x, int y, int w, Runnable action) {
            return addRenderableWidget(net.minecraft.client.gui.components.Button.builder(caption, ignored -> action.run()).bounds(x, y, w, 20).build());
        }
        @Override protected void init() {
            span = Math.min(420, width - 20); left = (width - span) / 2;
            var snapshot = runtime.reports(); shownRevision = snapshot.revision();
            if (selected.isEmpty()) selected = snapshot.scopes().keySet().stream().findFirst();
            shown = select(snapshot, new Query(selected, search, page, Math.max(1, (height - 186) / 46))); page = shown.page();
            button(t("djhacker.scope", selected.map(ScopeKey::value).orElseGet(() -> t("djhacker.scope.none").getString())), left, 32, span, () -> {
                if (shown.scopes().isEmpty()) return;
                int index = selected.map(shown.scopes()::indexOf).orElse(-1);
                selected = Optional.of(shown.scopes().get((index + 1) % shown.scopes().size())); page = 0; rebuildWidgets();
            });
            int cursor = searchBox == null ? search.length() : searchBox.getCursorPosition();
            var box = new net.minecraft.client.gui.components.EditBox(font, left, 66, span, 20, t("djhacker.search"));
            box.setMaxLength(256); box.setValue(search); box.setCursorPosition(Math.min(cursor, search.length())); box.setHighlightPos(Math.min(cursor, search.length()));
            box.setResponder(value -> { search = value; page = 0; }); addRenderableWidget(box); searchBox = box;
            int y = 92;
            for (Row row : shown.rows()) {
                final ScopeKey fixedScope = selected.orElseThrow(); final Row fixedRow = row;
                button(t("djhacker.row.delete", row.name(), t(row.pending() ? "djhacker.row.pending" : "djhacker.row.bound")), left, y, span,
                        () -> minecraft.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(yes -> {
                            if (yes) runtime.remove(fixedScope, fixedRow.uuid(), fixedRow.name());
                            minecraft.setScreen(this);
                        }, t("djhacker.confirm.delete"), t("djhacker.confirm.target", fixedRow.name(), fixedScope.value()))));
                y += 46;
            }
            button(t("djhacker.previous"), left, height - 78, (span - 8) / 3, () -> { page--; rebuildWidgets(); }).active = page > 0;
            button(t("djhacker.next"), left + (span - 8) / 3 + 4, height - 78, (span - 8) / 3, () -> { page++; rebuildWidgets(); }).active = page + 1 < shown.totalPages();
            button(t("djhacker.clear"), left + 2 * ((span - 8) / 3 + 4), height - 78, (span - 8) / 3, () -> {
                if (selected.isEmpty()) return;
                final ScopeKey fixedScope = selected.get();
                minecraft.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(yes -> {
                    if (yes) runtime.clear(fixedScope); minecraft.setScreen(this);
                }, t("djhacker.confirm.clear"), t("djhacker.confirm.scope", fixedScope.value())));
            }).active = selected.isPresent();
            button(t("gui.done"), left, height - 26, span, this::onClose);
        }
        @Override protected void rebuildWidgets() {
            restoreSearchFocus = searchBox != null && searchBox.isFocused(); super.rebuildWidgets();
        }
        @Override protected void setInitialFocus() {
            if (restoreSearchFocus && searchBox != null) setInitialFocus(searchBox); else super.setInitialFocus();
        }
        @Override public void tick() {
            Page next = select(runtime.reports(), new Query(selected, search, page, Math.max(1, (height - 186) / 46)));
            if (shownRevision != runtime.reports().revision() || !next.equals(shown)) rebuildWidgets();
        }
        @Override public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float dt) {
            super.render(g, mx, my, dt); g.drawCenteredString(font, title, width / 2, 12, 0xffffff);
            g.drawString(font, t("djhacker.search"), left, 55, 0xaaaaaa);
            int y = 115;
            for (Row row : shown.rows()) {
                g.drawString(font, row.uuid().map(UUID::toString).orElseGet(() -> t("djhacker.row.unbound").getString()), left, y, 0xaaaaaa);
                g.drawString(font, t("djhacker.row.time", row.reportedAt()), left, y + 10, 0xaaaaaa); y += 46;
            }
            if (shown.rows().isEmpty()) g.drawString(font, t("djhacker.empty"), left, 96, 0xaaaaaa);
            g.drawCenteredString(font, t("djhacker.page", page + 1, shown.totalPages()), width / 2, height - 91, 0xffffff);
            g.drawWordWrap(font, t(runtime.storeStatus().messageKey()), left, height - 54, span, 0xffcc66);
        }
        @Override public void onClose() { runtime.config().flush(); minecraft.setScreen(parent); }
    }
}
