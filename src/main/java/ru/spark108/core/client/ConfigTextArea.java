package ru.spark108.core.client;

import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.function.Consumer;

/** Uses the native text field for editing and wrapping, with a separate gutter for logical lines. */
final class ConfigTextArea extends AbstractScrollWidget {
    private static final int LINE = 9;
    private final Font font;
    private final int gutter;
    private final Field field;
    private int[] numbers = {1};
    private int cursorRow, numberedRow;
    private long blinkStart;

    ConfigTextArea(Font font, int x, int y, int width, int height, Consumer<String> listener) {
        super(x, y, width, height, Component.literal("Значение"));
        this.font = font;
        gutter = EditorLines.gutterWidth(font.width("0"));
        field = new Field(font, Math.max(1, width - gutter - totalInnerPadding()));
        field.setValueListener(text -> {
            numbers = field.numbers();
            listener.accept(text);
        });
        field.setCursorListener(this::cursorMoved);
    }

    void setValue(String text) {
        field.setSelecting(false);
        field.setValue(text);
        field.seekCursor(Whence.ABSOLUTE, 0);
    }

    private int textX() {
        return getX() + gutter + innerPadding();
    }

    private void cursorMoved() {
        blinkStart = Util.getMillis();
        cursorRow = field.getLineAtCursor();
        if (cursorRow < 0) cursorRow = field.getLineCount() - 1;
        numberedRow = cursorRow;
        while (numberedRow > 0 && numbers[numberedRow] == 0) numberedRow--;

        int top = cursorRow * LINE;
        int bottom = top + LINE + totalInnerPadding() - getHeight();
        setScrollAmount(Math.min(top, Math.max(bottom, scrollAmount())));
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (focused) blinkStart = Util.getMillis();
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (!isActive() || !isFocused()) return false;
        if (key == GLFW.GLFW_KEY_TAB && modifiers == 0) {
            field.insertText("  ");
            return true;
        }
        boolean handled = field.keyPressed(key);
        // Select-all updates both endpoints without firing the native cursor listener.
        if (Screen.isSelectAll(key)) cursorMoved();
        return handled;
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (!isActive() || !isFocused() || !StringUtil.isAllowedChatCharacter(character)) return false;
        field.insertText(String.valueOf(character));
        return true;
    }

    private void seek(double x, double y, boolean selecting) {
        field.setSelecting(selecting);
        field.seekCursorToPoint(Math.max(0, x - textX()), y - getY() - innerPadding() + scrollAmount());
        field.setSelecting(false);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (!isActive() || button != 0) return false;
        if (!withinContentAreaPoint(x, y)) return super.mouseClicked(x, y, button);
        seek(x, y, Screen.hasShiftDown());
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (super.mouseDragged(x, y, button, dx, dy)) return true;
        if (!isActive() || !isFocused() || button != 0) return false;
        seek(x, y, true);
        return true;
    }

    @Override
    protected int getInnerHeight() {
        return LINE * field.getLineCount();
    }

    @Override
    protected boolean scrollbarVisible() {
        return getMaxScrollAmount() > 0;
    }

    @Override
    protected double scrollRate() {
        return LINE / 2.0;
    }

    @Override
    protected void renderBackground(GuiGraphics g) {
        super.renderBackground(g);
        int divider = getX() + gutter;
        g.fill(getX() + 1, getY() + 1, divider, getY() + getHeight() - 1, EditorLines.BACKGROUND);
        g.fill(divider, getY() + 1, divider + 1, getY() + getHeight() - 1, EditorLines.DIVIDER);
    }

    @Override
    protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // AbstractScrollWidget already translates and clips the content.
        double start = scrollAmount() - innerPadding();
        int first = Math.max(0, (int) Math.floor(start / LINE));
        int limit = Math.min(field.getLineCount(), (int) Math.ceil((start + getHeight()) / LINE));
        int from = field.selectionStart();
        int to = field.selectionEnd();
        String text = field.value();
        for (int row = first; row < limit; row++) {
            int y = getY() + innerPadding() + row * LINE;
            if (numbers[row] != 0) {
                String label = Integer.toString(numbers[row]);
                int labelX = getX() + gutter - innerPadding() - font.width(label);
                g.drawString(font, label, labelX, y, row == numberedRow ? EditorLines.ACTIVE : EditorLines.NUMBER);
            }
            int begin = field.begin(row);
            int end = field.end(row);
            if (from != to && from <= end && to > begin) {
                int left = textX() + font.width(text.substring(begin, Math.max(from, begin)));
                int right = to > end ? getX() + getWidth() - innerPadding()
                        : textX() + font.width(text.substring(begin, to));
                g.fill(left, y, right, y + LINE, 0xff284f99);
            }
            g.drawString(font, text.substring(begin, end), textX(), y, 0xffe0e0e0);
            if (row == cursorRow && isFocused() && (Util.getMillis() - blinkStart) / 300 % 2 == 0) {
                int x = textX() + font.width(text.substring(begin, field.cursor()));
                g.fill(x, y - 1, x + 1, y + LINE, 0xffffffff);
            }
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, Component.translatable("gui.narrate.editBox", getMessage(), field.value()));
    }

    /** Keep Minecraft's protected StringView type inside its subclass. */
    private static final class Field extends MultilineTextField {
        Field(Font font, int width) {
            super(font, width);
        }

        int[] numbers() {
            var starts = new ArrayList<Integer>(getLineCount());
            for (var line : iterateLines()) starts.add(line.beginIndex());
            return EditorLines.numbers(value(), starts);
        }

        int begin(int row) { return getLineView(row).beginIndex(); }
        int end(int row) { return getLineView(row).endIndex(); }
        int selectionStart() { return getSelected().beginIndex(); }
        int selectionEnd() { return getSelected().endIndex(); }
    }
}
