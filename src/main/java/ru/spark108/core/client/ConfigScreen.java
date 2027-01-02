package ru.spark108.core.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.util.ChatComponentText;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigPacket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class ConfigScreen extends GuiScreen {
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
    private GuiTextField search;
    private ConfigTextArea editor;
    private GuiButton modButton, settings, document, choice, save, cancel, done;
    private final List<Runnable> actions = new ArrayList<>();

    private ConfigScreen(ConfigEditor.Response catalog) {
        browser = new ConfigBrowser(catalog.files, catalog.labels, catalog.protectedFiles);
        browser.enableSearch(catalog.searchable);
        mods = new Rows(browser.mods);
        files = new Rows(browser.files);
        fields = new Rows(browser.fields);
    }

    public static void receive(ConfigEditor.Response response) {
        Minecraft client = Minecraft.getMinecraft();
        if (response.files != null) {
            client.displayGuiScreen(new ConfigScreen(response));
        } else if (client.currentScreen instanceof ConfigScreen) {
            ConfigScreen screen = (ConfigScreen) client.currentScreen;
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
        } else if (response.error != null && client.thePlayer != null) {
            client.thePlayer.addChatMessage(new ChatComponentText(response.error));
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        actions.clear();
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
        done = button(right, height - 26, sidebar, "Готово", () -> mc.displayGuiScreen(null));
        String query = search == null ? "" : search.getText();
        search = new GuiTextField(fontRendererObj, right, height - 50, sidebar, 14);
        search.setMaxStringLength(128);
        search.setText(query);
        editor = new ConfigTextArea(fontRendererObj, 6, 51, leftWidth, height - 95, browser::setDraft);
        if (browser.address == null && !browser.files.isEmpty()) {
            select(browser.files.stream().filter(row -> !browser.isProtected(row.id))
                    .findFirst().orElse(browser.files.get(0)));
        } else {
            refresh();
        }
    }

    @SuppressWarnings("unchecked")
    private GuiButton button(int x, int y, int w, String title, Runnable action) {
        GuiButton button = new GuiButton(actions.size(), x, y, w, 20, title);
        actions.add(action);
        buttonList.add(button);
        return button;
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        actions.get(button.id).run();
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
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
        modButton.displayString = modLabel();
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
        document.displayString = browser.nested() ? "JSON5 ветки" : "Файл JSON5";
        cancel.displayString = browser.editing() ? "Отмена" : "Назад";
        editor.setValue(browser.draft);
        updateButtons();
        editor.focused = editor.visible && !search.isFocused();
    }

    private void updateButtons() {
        boolean ready = !browser.pending;
        boolean editing = browser.editing();
        boolean dirty = browser.dirty();
        settings.visible = document.visible = browser.currentField == null && !browser.isProtected(browser.address);
        settings.enabled = ready && browser.raw && !dirty;
        document.enabled = ready && browser.loaded() && !browser.raw;
        editor.visible = editing && browser.choices.isEmpty();
        choice.visible = !browser.choices.isEmpty();
        if (choice.visible) {
            choice.displayString = fit(browser.draft, leftWidth - 8);
        }
        choice.enabled = ready;
        cancel.visible = editing || browser.nested();
        save.visible = editing;
        cancel.enabled = ready;
        save.enabled = ready && dirty;
        done.enabled = !dirty && ready;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float delta) {
        updateButtons();
        drawDefaultBackground();
        super.drawScreen(mouseX, mouseY, delta);
        search.drawTextBox();
        if (editor.visible) {
            editor.draw();
        }
        tooltip = null;
        String file = browser.address == null ? "Настройки сервера" : path(browser.address);
        String heading = browser.nested() ? browser.location() : file;
        center(heading, 6, 10, leftWidth, WHITE);
        center(browser.searching() ? "Идёт поиск..." : "Поиск [?]", right, height - 61, files.w, WHITE);
        if (modMenu) {
            mods.draw(mouseX, mouseY, browser.mod().id, "");
        } else {
            files.draw(mouseX, mouseY, browser.address, browser.searching() ? "" : "Нет файлов");
        }
        if (overModButton(mouseX, mouseY)) {
            tooltip = browser.mod().title + "\nВыбрать мод";
        } else if (mouseX >= right && mouseX < right + files.w && mouseY >= height - 64 && mouseY < height - 50) {
            tooltip = SEARCH_TIP;
        }
        ConfigBrowser.Row current = browser.currentField;
        if (browser.isProtected(browser.address)) {
            center(ConfigEditor.PROTECTED, 6, 32, leftWidth, 0xffcc66);
        } else if (!browser.editing()) {
            String empty = browser.nested() ? "Пустая ветка" : "Нет настроек";
            fields.draw(mouseX, mouseY, null, browser.pending ? "" : empty);
        } else if (current != null) {
            center(current.title, 6, 32, leftWidth, WHITE);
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
        center(status, 6, height - 38, leftWidth, browser.error ? 0xff7777 : GRAY);
        if (mouseX <= leftWidth + 6 && mouseY >= height - 40 && mouseY < height - 27
                && !status.equals(fit(status, leftWidth))) {
            tooltip = status;
        }
        if (tooltip != null) {
            String text = ConfigBrowser.literal(tooltip);
            if (text.length() > 320) {
                text = text.substring(0, 317) + "...";
            }
            drawHoveringText(fontRendererObj.listFormattedStringToWidth(text, Math.min(width / 2 - 22, 240)),
                    mouseX, mouseY, fontRendererObj);
        }
    }

    private static String path(String address) {
        return "config/" + address.replace('.', '/') + ".json5";
    }

    private String fit(String text, int limit) {
        String line = ConfigBrowser.literal(text).replace("\n", "\\n").replace("\r", "\\r");
        return fontRendererObj.getStringWidth(line) <= limit ? line : fontRendererObj.trimStringToWidth(line, limit - fontRendererObj.getStringWidth("...")) + "...";
    }

    private void center(String text, int x, int y, int w, int color) {
        drawCenteredString(fontRendererObj, fit(text, w), x + w / 2, y, color);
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
    public void updateScreen() {
        search.updateCursorCounter();
        String request = browser.pollSearch();
        if (request != null) {
            ConfigPacket.send(request);
        }
    }

    @Override
    protected void keyTyped(char character, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            if (modMenu) {
                setModMenu(false);
            } else if (browser.editing() || browser.nested()) {
                cancel();
            } else {
                mc.displayGuiScreen(null);
            }
        } else if (!browser.pending || search.isFocused()) {
            if (key == Keyboard.KEY_S && isCtrlKeyDown() && browser.editing()) {
                save();
            } else if (search.textboxKeyTyped(character, key)) {
                filter(search.getText());
            } else if (editor.visible && editor.focused) {
                editor.type(character, key);
            }
        }
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        if (modMenu && !mods.contains(x, y) && !overModButton(x, y)) {
            setModMenu(false);
        }
        search.mouseClicked(x, y, button);
        editor.focused = editor.visible && editor.contains(x, y);
        if (button == 0 && editor.focused) {
            editor.click(x, y);
        } else if (button != 0 || !clickRow(x, y)) {
            super.mouseClicked(x, y, button);
        }
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int step = -Integer.signum(Mouse.getEventDWheel());
        if (step == 0) {
            return;
        }
        int x = Mouse.getEventX() * width / mc.displayWidth;
        int y = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        if (files.contains(x, y)) {
            (modMenu ? mods : files).scroll(step);
        } else if (!browser.editing() && fields.contains(x, y)) {
            fields.scroll(step);
        } else if (editor.visible && editor.contains(x, y)) {
            editor.scroll(step * 3);
        }
    }

    @Override
    protected void mouseClickMove(int x, int y, int button, long time) {
        if (dragging != null) {
            dragging.drag(y);
        } else if (button == 0 && editor.visible && editor.focused) {
            editor.drag(x, y);
        }
    }

    @Override
    protected void mouseMovedOrUp(int x, int y, int button) {
        dragging = null;
        super.mouseMovedOrUp(x, y, button);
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

        void draw(int mx, int my, String selected, String empty) {
            scroll(0);
            drawRect(x, y, x + w, y + h, 0x90000000);
            drawRect(x, y, x + w, y + 1, 0x80555555);
            drawRect(x, y + h - 1, x + w, y + h, 0x80555555);
            if (rows.isEmpty()) {
                center(empty, x, y + 10, w, GRAY);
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
                    drawRect(x, top, end, top + ROW_HEIGHT, 0xff808080);
                    drawRect(x + 1, top + 1, end - 1, top + ROW_HEIGHT - 1, 0xff000000);
                } else if (hovered) {
                    drawRect(x, top, end, top + ROW_HEIGHT, 0x35ffffff);
                }
                int color = this == fields && browser.matches(row.id) ? 0xffff55 : WHITE;
                fontRendererObj.drawStringWithShadow(fit(row.title, limit), x + 5, top + 4, color);
                fontRendererObj.drawStringWithShadow(fit(detail, limit), x + 5, top + 14, locked ? 0xffcc66 : GRAY);
            }
            if (maxOffset() > 0) {
                int thumb = thumbHeight();
                int top = y + offset * (h - thumb) / maxOffset();
                drawRect(end, y, end + 6, y + h, 0xff000000);
                drawRect(end, top, end + 6, top + thumb, 0xff808080);
                drawRect(end, top, end + 5, top + thumb - 1, 0xffc0c0c0);
            }
        }
    }
}
