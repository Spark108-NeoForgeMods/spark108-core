package ru.spark108.core.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigPacket;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

public final class ConfigScreen extends Screen {
    private static final int WHITE = 0xffffff;
    private static final int GRAY = 0xbfbfbf;
    private static final int ROW_HEIGHT = 26;
    private static final String SEARCH_TIP = "Поиск по модам, файлам, ключам, названиям, значениям и комментариям.";
    private final ConfigBrowser browser;
    private final Rows mods;
    private final Rows files;
    private final Rows fields;
    private final Deque<Integer> parentOffsets = new ArrayDeque<>();
    private boolean modMenu;
    private Rows dragging;
    private String tooltip;
    private int right;
    private int leftWidth;
    private EditBox search;
    private ConfigTextArea editor;
    private Button modButton, settings, document, choice, save, cancel, done;

    private ConfigScreen(ConfigEditor.Response catalog) {
        super(Component.literal("Настройки сервера"));
        browser = new ConfigBrowser(catalog.files, catalog.labels, catalog.protectedFiles);
        browser.enableSearch(catalog.searchable);
        mods = new Rows(browser.mods);
        files = new Rows(browser.files);
        fields = new Rows(browser.fields);
    }

    public static void receive(ConfigEditor.Response response) {
        Minecraft client = Minecraft.getInstance();
        if (response.files != null) {
            client.setScreen(new ConfigScreen(response));
        } else if (client.screen instanceof ConfigScreen screen) {
            if (response.accessDenied) {
                screen.browser.receive(response);
                screen.refresh();
                return;
            }
            if (response.query != null) {
                if (screen.browser.receiveSearch(response)) {
                    screen.files.offset = 0;
                    if (screen.browser.isProtected(screen.browser.address)) {
                        screen.refresh();
                    }
                }
                return;
            }
            if (screen.browser.pending && (response.address == null || response.address.equals(screen.browser.address))) {
                boolean opening = !screen.browser.loaded();
                screen.browser.receive(response);
                if (response.error == null || response.protectedFiles != null) {
                    if (opening) screen.revealMatch();
                    screen.refresh();
                } else {
                    screen.updateButtons();
                }
            }
        } else if (response.error != null && client.player != null) {
            client.player.displayClientMessage(Component.literal(response.error), false);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        int sidebar = Math.min(192, Math.max(108, width / 3));
        right = width - sidebar - 6;
        leftWidth = right - 12;
        mods.place(right, 26, sidebar, height - 90);
        files.place(right, 26, sidebar, height - 90);
        fields.place(6, 51, leftWidth, height - 95);
        modButton = button(right, 4, sidebar, modLabel(), () -> setModMenu(!modMenu));
        int half = (leftWidth - 4) / 2;
        settings = button(6, 26, half, "Настройки", this::cancel);
        document = button(10 + half, 26, half, "Файл JSON5", () -> edit(null));
        choice = button(6, 56, leftWidth, "", () -> {
            browser.cycle();
            updateButtons();
        });
        cancel = button(6, height - 26, half, "Отмена", this::cancel);
        save = button(10 + half, height - 26, half, "Сохранить", this::save);
        done = button(right, height - 26, sidebar, "Готово", () -> super.onClose());
        String query = search == null ? "" : search.getValue();
        search = addRenderableWidget(new EditBox(font, right, height - 50, sidebar, 14, Component.literal("Поиск")));
        search.setMaxLength(128);
        search.setValue(query);
        search.setResponder(this::filter);
        editor = addRenderableWidget(new ConfigTextArea(font, 6, 51, leftWidth - 8, height - 95, browser::setDraft));
        if (browser.address == null && !browser.files.isEmpty()) {
            select(browser.files.stream().filter(row -> !browser.isProtected(row.id))
                    .findFirst().orElse(browser.files.get(0)));
        } else {
            refresh();
        }
    }

    private Button button(int x, int y, int w, String title, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(title), button -> action.run())
                .bounds(x, y, w, 20).build());
    }

    private String modLabel() {
        return fit(browser.mod().title, files.w - 24) + (modMenu ? "  ^" : "  v");
    }

    private boolean overModButton(int x, int y) {
        return x >= right && x < right + files.w && y >= 4 && y < 24;
    }

    private void setModMenu(boolean open) {
        modMenu = open;
        if (open) {
            mods.offset = 0;
            mods.scroll(browser.mods.indexOf(browser.mod()) - mods.visible() / 2);
        }
        modButton.setMessage(Component.literal(modLabel()));
    }

    private void filter(String query) {
        browser.filter(query);
        files.offset = 0;
        revealMatch();
    }

    private void revealMatch() {
        int index = browser.firstMatch();
        if (index >= 0 && (index < fields.offset || index >= fields.offset + fields.visible())) {
            fields.scroll(index - fields.offset - fields.visible() / 2);
        }
    }

    private void select(ConfigBrowser.Row row) {
        if (browser.pending || browser.dirty()) {
            return;
        }
        parentOffsets.clear();
        fields.offset = 0;
        String request = browser.open(row.id);
        if (request != null) {
            ConfigPacket.send(request);
        }
        refresh();
    }

    private void edit(String key) {
        setFocused(null);
        browser.edit(key);
        if (!browser.editing()) {
            parentOffsets.push(fields.offset);
            fields.offset = 0;
            revealMatch();
        }
        refresh();
    }

    private void cancel() {
        if (!browser.pending) {
            if (browser.editing()) {
                browser.cancel();
            } else if (browser.nested()) {
                browser.up();
                fields.offset = parentOffsets.isEmpty() ? 0 : parentOffsets.pop();
            }
            refresh();
        }
    }

    private void save() {
        if (!browser.pending && browser.dirty()) {
            try {
                ConfigPacket.send(browser.save());
            } catch (IllegalArgumentException invalid) {
                browser.fail(invalid.getMessage());
            }
            updateButtons();
        }
    }

    private void refresh() {
        document.setMessage(Component.literal(browser.nested() ? "JSON5 ветки" : "Файл JSON5"));
        cancel.setMessage(Component.literal(browser.editing() ? "Отмена" : "Назад"));
        editor.setValue(browser.draft);
        updateButtons();
        if (!search.isFocused()) {
            setFocused(editor.visible ? editor : null);
        }
    }

    private void updateButtons() {
        boolean ready = !browser.pending;
        boolean editing = browser.editing();
        boolean dirty = browser.dirty();
        settings.visible = document.visible = browser.currentField == null && !browser.isProtected(browser.address);
        settings.active = ready && browser.raw && !dirty;
        document.active = ready && browser.loaded() && !browser.raw;
        editor.visible = editing && browser.choices.isEmpty();
        choice.visible = !browser.choices.isEmpty();
        if (choice.visible) {
            choice.setMessage(Component.literal(fit(browser.draft, leftWidth - 8)));
        }
        choice.active = ready;
        cancel.visible = editing || browser.nested();
        save.visible = editing;
        cancel.active = ready;
        save.active = ready && dirty;
        done.active = !dirty && ready;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        updateButtons();
        super.render(g, mouseX, mouseY, delta);
        tooltip = null;
        String file = browser.address == null ? "Настройки сервера" : path(browser.address);
        String heading = browser.nested() ? browser.location() : file;
        center(g, heading, 6, 10, leftWidth, WHITE);
        center(g, browser.searching() ? "Идёт поиск..." : "Поиск [?]", right, height - 61, files.w, WHITE);
        if (modMenu) {
            mods.draw(g, mouseX, mouseY, browser.mod().id, "");
        } else {
            files.draw(g, mouseX, mouseY, browser.address, browser.searching() ? "" : "Нет файлов");
        }
        if (overModButton(mouseX, mouseY)) {
            tooltip = browser.mod().title + "\nВыбрать мод";
        } else if (mouseX >= right && mouseX < right + files.w && mouseY >= height - 64 && mouseY < height - 50) {
            tooltip = SEARCH_TIP;
        }
        ConfigBrowser.Row current = browser.currentField;
        if (browser.isProtected(browser.address)) {
            center(g, ConfigEditor.PROTECTED, 6, 32, leftWidth, 0xffcc66);
        } else if (!browser.editing()) {
            String empty = browser.nested() ? "Пустая ветка" : "Нет настроек";
            fields.draw(g, mouseX, mouseY, null, browser.pending ? "" : empty);
        } else if (current != null) {
            center(g, current.title, 6, 32, leftWidth, WHITE);
        }
        if (mouseX <= leftWidth + 6) {
            if (mouseY >= 8 && mouseY < 21 && (browser.nested() || !file.equals(fit(file, leftWidth)))) {
                tooltip = browser.nested() ? file + "\n" + heading : file;
            } else if (current != null && mouseY >= 30 && mouseY < 43) {
                tooltip = current.tooltip();
            }
        }
        String status = browser.status;
        if (status.isEmpty()) {
            if (browser.dirty()) {
                status = "Сохраните или отмените изменения";
            } else if (choice.visible) {
                status = "Нажмите на значение, чтобы сменить его";
            } else if (browser.nested() && !browser.editing() && browser.fields.isEmpty()) {
                status = "Откройте JSON5 ветки";
            } else if (browser.loaded() && !browser.editing() && !browser.fields.isEmpty()) {
                status = "Выберите параметр для изменения";
            }
        }
        center(g, status, 6, height - 38, leftWidth, browser.error ? 0xff7777 : GRAY);
        if (mouseX <= leftWidth + 6 && mouseY >= height - 40 && mouseY < height - 27
                && !status.equals(fit(status, leftWidth))) {
            tooltip = status;
        }
        if (tooltip != null) {
            String text = ConfigBrowser.literal(tooltip);
            if (text.length() > 320) {
                text = text.substring(0, 317) + "...";
            }
            setTooltipForNextRenderPass(Component.literal(text));
        }
    }

    private static String path(String address) {
        return "config/" + address.replace('.', '/') + ".json5";
    }

    private String fit(String text, int limit) {
        String line = ConfigBrowser.literal(text).replace("\n", "\\n").replace("\r", "\\r");
        return font.width(line) <= limit ? line : font.plainSubstrByWidth(line, limit - font.width("...")) + "...";
    }

    private void center(GuiGraphics g, String text, int x, int y, int w, int color) {
        g.drawCenteredString(font, fit(text, w), x + w / 2, y, color);
    }

    private boolean clickRow(int x, int y) {
        Rows sidebar = modMenu ? mods : files;
        Rows list = sidebar.contains(x, y) ? sidebar : !browser.editing() && fields.contains(x, y) ? fields : null;
        if (list == null) {
            return false;
        }
        if (x >= list.x + list.w - 6 && list.maxOffset() > 0) {
            dragging = list;
            list.drag(y);
        } else if (list == mods || !browser.pending && !browser.dirty()) {
            int index = list.offset + (y - list.y) / ROW_HEIGHT;
            if (index < list.rows.size() && index < list.offset + list.visible()) {
                ConfigBrowser.Row row = list.rows.get(index);
                if (list == mods) {
                    browser.selectMod(row.id);
                    files.offset = 0;
                    setModMenu(false);
                    revealMatch();
                } else if (list == files) {
                    select(row);
                } else {
                    edit(row.id);
                }
            }
        }
        return true;
    }

    @Override
    public void tick() {
        super.tick();
        String request = browser.pollSearch();
        if (request != null) {
            ConfigPacket.send(request);
        }
    }

    @Override
    public void onClose() {
        if (modMenu) {
            setModMenu(false);
        } else if (browser.editing() || browser.nested()) {
            cancel();
        } else {
            super.onClose();
        }
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_S && hasControlDown() && browser.editing()) {
            save();
            return true;
        }
        if (browser.pending && !search.isFocused() && key != GLFW.GLFW_KEY_ESCAPE) {
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return (!browser.pending || search.isFocused()) && super.charTyped(character, modifiers);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (modMenu && !mods.contains((int) x, (int) y) && !overModButton((int) x, (int) y)) {
            setModMenu(false);
        }
        if (button == 0 && clickRow((int) x, (int) y)) {
            return true;
        }
        boolean wasEditing = editor.visible;
        boolean handled = super.mouseClicked(x, y, button);
        if (!wasEditing && editor.visible) {
            setFocused(editor);
        }
        return handled;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        int step = -(int) Math.signum(vertical);
        if (files.contains((int) x, (int) y)) {
            (modMenu ? mods : files).scroll(step);
        } else if (!browser.editing() && fields.contains((int) x, (int) y)) {
            fields.scroll(step);
        } else {
            return super.mouseScrolled(x, y, horizontal, vertical);
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging != null) {
            dragging.drag((int) y);
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        dragging = null;
        return super.mouseReleased(x, y, button);
    }

    private final class Rows {
        final List<ConfigBrowser.Row> rows;
        int x, y, w, h, offset;

        Rows(List<ConfigBrowser.Row> rows) {
            this.rows = rows;
        }

        void place(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            scroll(0);
        }

        int visible() {
            return Math.max(1, h / ROW_HEIGHT);
        }

        int maxOffset() {
            return Math.max(0, rows.size() - visible());
        }

        boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }

        void scroll(int step) {
            offset = Math.max(0, Math.min(maxOffset(), offset + step));
        }

        int thumbHeight() {
            return Math.max(12, h * visible() / rows.size());
        }

        void drag(int my) {
            if (maxOffset() == 0) {
                offset = 0;
                return;
            }
            int thumb = thumbHeight();
            int target = Math.round((my - y - thumb / 2f) * maxOffset() / (h - thumb));
            scroll(target - offset);
        }

        void draw(GuiGraphics g, int mx, int my, String selected, String empty) {
            scroll(0);
            g.fill(x, y, x + w, y + h, 0x90000000);
            g.fill(x, y, x + w, y + 1, 0x80555555);
            g.fill(x, y + h - 1, x + w, y + h, 0x80555555);
            if (rows.isEmpty()) {
                center(g, empty, x, y + 10, w, GRAY);
                return;
            }
            int end = x + w - (maxOffset() > 0 ? 6 : 0);
            int limit = end - x - 10;
            for (int i = 0; i < visible() && i + offset < rows.size(); i++) {
                ConfigBrowser.Row row = rows.get(i + offset);
                int top = y + i * ROW_HEIGHT;
                boolean hovered = mx >= x && mx < end && my >= top && my < top + ROW_HEIGHT;
                boolean locked = this == files && browser.isProtected(row.id);
                String detail = locked ? ConfigEditor.PROTECTED + " · " + row.detail : row.detail;
                if (hovered && (locked || !row.description.isEmpty() || !row.title.equals(row.originalTitle)
                        || !fit(row.title, limit).equals(row.title) || !fit(detail, limit).equals(detail))) {
                    tooltip = row.tooltip() + "\n" + (this == files ? path(row.id) : row.detail);
                    if (locked) {
                        tooltip += "\n" + ConfigEditor.PROTECTED;
                    }
                }
                if (row.id.equals(selected)) {
                    g.fill(x, top, end, top + ROW_HEIGHT, 0xff808080);
                    g.fill(x + 1, top + 1, end - 1, top + ROW_HEIGHT - 1, 0xff000000);
                } else if (hovered) {
                    g.fill(x, top, end, top + ROW_HEIGHT, 0x35ffffff);
                }
                int color = this == fields && browser.matches(row.id) ? 0xffff55 : WHITE;
                g.drawString(font, fit(row.title, limit), x + 5, top + 4, color);
                g.drawString(font, fit(detail, limit), x + 5, top + 14, locked ? 0xffcc66 : GRAY);
            }
            if (maxOffset() > 0) {
                int thumb = thumbHeight();
                int top = y + offset * (h - thumb) / maxOffset();
                g.fill(end, y, end + 6, y + h, 0xff000000);
                g.fill(end, top, end + 6, top + thumb, 0xff808080);
                g.fill(end, top, end + 5, top + thumb - 1, 0xffc0c0c0);
            }
        }
    }
}
