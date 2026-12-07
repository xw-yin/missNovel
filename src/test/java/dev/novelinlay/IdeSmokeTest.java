package dev.novelinlay;

import com.intellij.openapi.application.*;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.util.xmlb.XmlSerializer;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Runs only in the isolated test plugin assembled by smoke-test.py. */
public final class IdeSmokeTest implements ApplicationStarter {
    @Override public String getCommandName() { return "novel-inlay-smoke"; }
    @Override public boolean isHeadless() { return !Boolean.getBoolean("novel.test.gui"); }
    @Override public int getRequiredModality() { return NOT_IN_EDT; }

    @Override public void main(List<String> args) {
        try {
            boolean restore = args.contains("restore");
            Application app = ApplicationManager.getApplication();
            NovelReader reader = NovelReader.getInstance();
            if (!restore && Boolean.getBoolean("novel.test.big5")) encodingPreviewTest(app);
            app.invokeAndWait(() -> {
                if (restore) reader.start(null);
                else reader.importFile(Path.of(System.getProperty("novel.test.source")), null,
                        Boolean.getBoolean("novel.test.big5") ? "Big5" : TextEncoding.AUTO);
            });
            long deadline = System.nanoTime() + 30_000_000_000L;
            boolean[] loaded = {false};
            while (!loaded[0] && System.nanoTime() < deadline) {
                Thread.sleep(100);
                app.invokeAndWait(() -> loaded[0] = reader.hasBook());
            }
            require(loaded[0], "book background import / startup restore");
            if (Boolean.getBoolean("novel.test.big5")) {
                require(reader.currentBook().text().contains("繁體中文與遠方的燈光"), "Big5 import / restart preserves original characters");
            }
            if (Boolean.getBoolean("novel.test.epub")) {
                require(reader.getState().title.equals("星河旅行"), "EPUB metadata title survives import / restart");
                require(reader.currentBook().chapters().stream().map(NovelBook.Chapter::title).toList()
                        .equals(List.of("晨光启程", "远方港口")), "EPUB chapter labels survive import / restart");
                require(reader.currentBook().pages().get(reader.currentBook().chapters().get(1).page()).equals("抵达"),
                        "EPUB chapter points to the correct content after import / restart");
            }
            if (Boolean.getBoolean("novel.test.gui")) {
                guiTest(app, reader);
                System.out.println("IDE_SMOKE_PASS gui");
                System.exit(0);
            }
            if (!restore) shelfSwitchTest(app, reader);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            app.invokeAndWait(() -> {
                Editor editor = null;
                try {
                    require(ActionManager.getInstance().getAction("NovelInlay.Import") != null, "registered menu actions");
                    require(ActionManager.getInstance().getAction("NovelInlay.ZlibLogin") != null, "zlib login action registered");
                    require(ActionManager.getInstance().getAction("NovelInlay.Search") != null, "search and download action registered");
                    require(ActionManager.getInstance().getAction("NovelInlay.Bookshelf") != null, "bookshelf menu registered");
                    var shelfState = reader.getState();
                    require(shelfState.titles.containsValue("shelf-second.txt") && shelfState.titles.size() == 2,
                            "book titles survive multi-book switching and restart");
                    require(NovelShelf.list(NovelReader.cacheDirectory(), shelfState.titles, shelfState.positions,
                            shelfState.bookId, () -> {}).size() == 2, "two cached books discoverable in IDE");
                    var bookshelfDialog = new BookshelfDialog(null,
                            NovelShelf.list(NovelReader.cacheDirectory(), shelfState.titles, shelfState.positions, shelfState.bookId, () -> {}));
                    try {
                        require(bookshelfDialog.selectedEntry() != null && bookshelfDialog.selectedEntry().id().equals(shelfState.bookId),
                                "bookshelf dialog pre-selects current book");
                        bookshelfDialog.filterField.setText("shelf-second");
                        require(bookshelfDialog.list.getModel().getSize() == 1, "bookshelf dialog filters entries");
                        bookshelfDialog.filterField.setText("non-existent-book");
                        require(bookshelfDialog.list.getModel().getSize() == 0 && !bookshelfDialog.isOKActionEnabled(),
                                "bookshelf dialog disables open when empty");
                    } finally { bookshelfDialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE); }
                    var searchDialog = new ReaderActions.SearchDialog(null);
                    try {
                        require(searchDialog.doValidate() != null, "search dialog rejects empty query");
                        searchDialog.query.setText("三体 刘慈欣");
                        require(searchDialog.doValidate() == null, "search dialog accepts valid query");
                        searchDialog.format.setSelectedItem("EPUB");
                        require(searchDialog.selectedExtensions().equals(List.of("epub")), "search dialog selects format filter");
                    } finally { searchDialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE); }
                    require(ActionManager.getInstance().getAction("NovelInlay.Interval") != null, "interval menu registered");
                    require(ActionManager.getInstance().getAction("NovelInlay.Chapters") != null, "chapter menu registered");
                    var novel = reader.currentBook();
                    require(novel.chapters().size() == 2, "import indexes sample chapters");
                    if (restore) require(reader.position().toString().equals(Files.readString(PathManager.getConfigDir().resolve("expected-position.txt"))),
                            "actual IDE restart restores exact reading position");
                    if (restore) require(!reader.isEnabled() && reader.getDisplayLines() == 5, "restart keeps display closed and custom line count");
                    reader.setEnabled(true);
                    reader.setDisplayLines(1);
                    if (restore) require(reader.getIntervalSeconds() == 2 && !reader.isPlaying(), "restart restores custom interval and manual mode");
                    var legacy = XmlSerializer.deserialize(new org.jdom.Element("ReaderState"), NovelReader.ReaderState.class);
                    require(legacy.intervalSeconds == 8 && legacy.enabled && legacy.displayLines == 1 && legacy.offsets.isEmpty()
                            && ZlibSource.DEFAULT_DOMAIN.equals(legacy.zlibDomain) && legacy.zlibAccount.isEmpty(), "old settings remain compatible");
                    require(ActionManager.getInstance().getAction("NovelInlay.Visibility") != null
                            && ActionManager.getInstance().getAction("NovelInlay.DisplayLines") != null, "display actions registered");
                    try { reader.setDisplayLines(0); throw new AssertionError("accepted zero lines"); }
                    catch (IllegalArgumentException expected) { }
                    try { reader.setDisplayLines(11); throw new AssertionError("accepted too many lines"); }
                    catch (IllegalArgumentException expected) { }
                    reader.setIntervalSeconds(1);
                    reader.setIntervalSeconds(3600);
                    reader.setIntervalSeconds(2);
                    try { reader.setIntervalSeconds(0); throw new AssertionError("accepted zero interval"); }
                    catch (IllegalArgumentException expected) { }
                    try { reader.setIntervalSeconds(3601); throw new AssertionError("accepted excessive interval"); }
                    catch (IllegalArgumentException expected) { }
                    require(reader.getIntervalSeconds() == 2, "invalid interval preserves previous value");
                    Document document = EditorFactory.getInstance().createDocument("fun main() {\n    println(\"hello\")\n}\n");
                    String original = document.getText();
                    long stamp = document.getModificationStamp();
                    editor = EditorFactory.getInstance().createEditor(document, null, EditorKind.MAIN_EDITOR);
                    editor.getComponent().setSize(900, 600);
                    editor.getComponent().doLayout();
                    var render = NovelReader.class.getDeclaredMethod("render", Editor.class);
                    render.setAccessible(true);
                    editor.getCaretModel().moveToOffset(15);
                    render.invoke(reader, editor);
                    var inlays = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength());
                    require(inlays.size() == 1 && inlays.getFirst().getOffset() == 15, "real block inlay at caret");
                    require(inlays.getFirst().getHeightInPixels() > 0, "renderer size");
                    var customScheme = new com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl(null);
                    var darkGreen = new java.awt.Color(0x2E, 0x8B, 0x57);
                    var langKey = com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey(
                            "NOVEL_TEST_LANG_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT);
                    customScheme.setAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT,
                            new com.intellij.openapi.editor.markup.TextAttributes(new java.awt.Color(0x80, 0x80, 0x80), null, null, null, java.awt.Font.ITALIC));
                    customScheme.setAttributes(langKey,
                            new com.intellij.openapi.editor.markup.TextAttributes(darkGreen, null, null, null, java.awt.Font.PLAIN));
                    var mergedColor = NovelRenderer.mergeAttributes(customScheme,
                            new com.intellij.openapi.editor.colors.TextAttributesKey[]{
                                    DefaultLanguageHighlighterColors.LINE_COMMENT, langKey});
                    require(mergedColor != null && darkGreen.equals(mergedColor.getForegroundColor()),
                            "language-specific comment color overrides default line comment");
                    require(NovelRenderer.commentAttributes(editor) != null && ((NovelRenderer) inlays.getFirst().getRenderer()).color() != null,
                            "commentAttributes resolves editor comment color");
                    editor.getCaretModel().moveToOffset(0);
                    render.invoke(reader, editor);
                    inlays = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength());
                    require(inlays.size() == 1 && inlays.getFirst().getOffset() == 0, "caret follow replaces old inlay");
                    reader.turn(1000000);
                    require(!reader.isPlaying(), "stop at end");
                    reader.turn(-1000000);
                    require(reader.page() == 0, "previous boundary");
                    render.invoke(reader, editor);
                    var block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    var outside = press(editor, null, java.awt.event.MouseEvent.BUTTON1, 1);
                    reader.mousePressed(outside);
                    require(reader.page() == 0 && !outside.isConsumed(), "code clicks pass through");
                    var right = press(editor, block, java.awt.event.MouseEvent.BUTTON3, 1, 10);
                    require(((NovelRenderer) block.getRenderer()).getContextMenuGroupId(block) == null, "inlay disables context menu");
                    reader.mousePressed(right);
                    require(right.isConsumed() && !reader.isEnabled()
                            && editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).isEmpty(),
                            "right click closes novel display without context menu");
                    var rightRelease = release(editor, block, java.awt.event.MouseEvent.BUTTON3);
                    reader.mouseReleased(rightRelease);
                    require(rightRelease.isConsumed(), "right release suppressed to avoid fallback menu");
                    reader.setEnabled(true);
                    render.invoke(reader, editor);
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    var firstNext = ((NovelRenderer) block.getRenderer()).window().next();
                    var left = press(editor, block, java.awt.event.MouseEvent.BUTTON1, 1);
                    reader.mousePressed(left);
                    require(reader.position().equals(firstNext) && left.isConsumed() && !reader.isPlaying(), "novel click advances once in manual mode");
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    reader.mousePressed(press(editor, block, java.awt.event.MouseEvent.BUTTON1, 2));
                    require(reader.position().equals(firstNext), "double click second press does not skip another page");
                    var secondNext = ((NovelRenderer) block.getRenderer()).window().next();
                    reader.mousePressed(press(editor, block, java.awt.event.MouseEvent.BUTTON1, 1));
                    require(reader.position().equals(secondNext) && editor.getCaretModel().getOffset() == 0, "next click advances without moving caret");
                    reader.selectChapter("another-book", 1);
                    reader.selectChapter(novel.id(), -1);
                    reader.selectChapter(novel.id(), 2);
                    require(reader.position().equals(secondNext), "stale book and invalid chapter selections leave progress intact");
                    reader.selectChapter(novel.id(), 1);
                    require(reader.page() == novel.chapters().get(1).page() && !reader.isPlaying(),
                            "chapter selection lands on heading and preserves manual mode");
                    reader.turn(1);
                    var beforeResize = reader.position();
                    reader.setDisplayLines(5);
                    require(reader.position().equals(beforeResize), "changing lines preserves exact position");
                    render.invoke(reader, editor);
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    var fiveLines = (NovelRenderer) block.getRenderer();
                    require(fiveLines.window().lines().size() == 5, "renderer displays five body lines");
                    var fiveBounds = block.getBounds();
                    require(fiveBounds != null, "five-line inlay bounds available");
                    int lh = fiveLines.lineHeight();
                    var midClick = press(editor, block, java.awt.event.MouseEvent.BUTTON1, 1, fiveBounds.y + 2 + lh * 2 + lh / 2);
                    reader.mousePressed(midClick);
                    require(midClick.isConsumed() && reader.position().equals(beforeResize), "middle line click consumes without paging");
                    var firstClick = press(editor, block, java.awt.event.MouseEvent.BUTTON1, 1, fiveBounds.y + 4);
                    reader.mousePressed(firstClick);
                    require(firstClick.isConsumed() && reader.position().equals(fiveLines.window().previous()),
                            "first line click pages backward");
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    var prevRenderer = (NovelRenderer) block.getRenderer();
                    var prevBounds = block.getBounds();
                    int prevBodyLines = prevRenderer.window().lines().size();
                    var lastClick = press(editor, block, java.awt.event.MouseEvent.BUTTON1, 1,
                            prevBounds.y + 2 + prevRenderer.lineHeight() * (prevBodyLines - 1) + prevRenderer.lineHeight() / 2);
                    reader.mousePressed(lastClick);
                    require(lastClick.isConsumed() && reader.position().equals(beforeResize),
                            "last line click pages forward back to position");
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    int fiveHeight = block.getHeightInPixels();
                    reader.setDisplayLines(1);
                    block = editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).getFirst();
                    require(((NovelRenderer) block.getRenderer()).window().lines().size() == 1
                            && block.getHeightInPixels() < fiveHeight, "one-line setting immediately shrinks inlay");
                    reader.setDisplayLines(5);
                    reader.setEnabled(false);
                    require(editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).isEmpty(), "close immediately removes text");
                    render.invoke(reader, editor);
                    var tick = NovelReader.class.getDeclaredMethod("tick");
                    tick.setAccessible(true);
                    tick.invoke(reader);
                    require(editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).isEmpty()
                            && reader.position().equals(beforeResize), "closed display stays hidden without advancing");
                    reader.setEnabled(true);
                    render.invoke(reader, editor);
                    require(editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).size() == 1
                            && reader.position().equals(beforeResize), "reopen restores same reading position");
                    reader.setEnabled(false);
                    Files.writeString(PathManager.getConfigDir().resolve("expected-position.txt"), reader.position().toString());
                    var state = reader.getState();
                    state.zlibDomain = "https://z-library.ec";
                    state.zlibAccount = "reader@example.com";
                    var restored = XmlSerializer.deserialize(XmlSerializer.serialize(state), NovelReader.ReaderState.class);
                    require(restored.positions.equals(state.positions) && restored.bookId.equals(state.bookId) && restored.titles.equals(state.titles), "progress XML roundtrip");
                    require(restored.intervalSeconds == 2 && !restored.playing && !restored.enabled && restored.displayLines == 5
                            && restored.offsets.equals(state.offsets)
                            && "https://z-library.ec".equals(restored.zlibDomain)
                            && "reader@example.com".equals(restored.zlibAccount), "display, offsets, mode, zlib domain and interval XML roundtrip");
                    render.invoke(reader, editor);
                    require(document.getText().equals(original) && document.getModificationStamp() == stamp, "no source text or modification-stamp changes");
                    if (restore) {
                        String activeId = reader.getState().bookId;
                        reader.deleteBook(activeId);
                        require(!reader.hasBook() && !reader.getState().titles.containsKey(activeId)
                                && editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).isEmpty(),
                                "deleteBook clears active book, metadata, and editor inlay");
                    }
                    reader.dispose();
                    require(editor.getInlayModel().getBlockElementsInRange(0, document.getTextLength()).isEmpty(), "dispose removes inlay");
                } catch (Throwable e) { failure.set(e); }
                finally { if (editor != null) EditorFactory.getInstance().releaseEditor(editor); }
            });
            if (failure.get() != null) throw new AssertionError(failure.get());
            com.intellij.configurationStore.StoreUtil.saveSettings(app, true);
            Path settings = PathManager.getConfigDir().resolve("options/novel-inlay.xml");
            long saveDeadline = System.nanoTime() + 15_000_000_000L;
            while (!Files.exists(settings) && System.nanoTime() < saveDeadline) Thread.sleep(100);
            require(Files.exists(settings), "IDE wrote persistent state to disk");
            System.out.println("IDE_SMOKE_PASS " + (restore ? "restart" : "import"));
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void encodingPreviewTest(Application app) throws Exception {
        AtomicReference<TxtImportDialog> dialog = new AtomicReference<>();
        app.invokeAndWait(() -> {
            var d = new TxtImportDialog(null, Path.of(System.getProperty("novel.test.source")));
            dialog.set(d);
            d.encoding.setSelectedItem("UTF-16BE");
            d.encoding.setSelectedItem("Big5");
        });
        try {
            long deadline = System.nanoTime() + 30_000_000_000L;
            boolean[] ready = {false};
            while (!ready[0] && System.nanoTime() < deadline) {
                Thread.sleep(100);
                app.invokeAndWait(() -> ready[0] = "Big5".equals(dialog.get().selectedEncoding()));
            }
            require(ready[0], "encoding preview finishes after rapid encoding changes");
            app.invokeAndWait(() -> {
                var d = dialog.get();
                require(d.preview.getText().contains("繁體中文與遠方的燈光") && d.doValidate() == null,
                        "Big5 preview and import validation");
                d.encoding.setSelectedItem("UTF-8");
                require(d.selectedEncoding() == null && d.doValidate() != null,
                        "changing encoding immediately invalidates previous preview");
            });
            boolean[] failed = {false};
            deadline = System.nanoTime() + 30_000_000_000L;
            while (!failed[0] && System.nanoTime() < deadline) {
                Thread.sleep(100);
                app.invokeAndWait(() -> failed[0] = dialog.get().status.getText().equals("无法使用当前编码导入"));
            }
            require(failed[0], "wrong encoding shows failure instead of enabling import");
        } finally {
            app.invokeAndWait(() -> dialog.get().close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE));
        }
    }

    private static void shelfSwitchTest(Application app, NovelReader reader) throws Exception {
        var first = reader.getState();
        String firstId = first.bookId;
        first.positions.put(first.bookId, 1);
        first.offsets.put(first.bookId, 3);
        app.invokeAndWait(() -> reader.loadState(first));
        Path secondPath = PathManager.getConfigDir().resolve("shelf-second.txt");
        Files.writeString(secondPath, "第一章 第二本测试小说\n" + "这是第二本原创测试小说正文。".repeat(40));
        app.invokeAndWait(() -> reader.importFile(secondPath, null));
        awaitBook(app, reader);
        Files.delete(secondPath);
        var second = reader.getState();
        String secondId = second.bookId;
        second.positions.put(second.bookId, 1);
        second.offsets.put(second.bookId, 2);
        app.invokeAndWait(() -> reader.loadState(second));
        var entries = NovelShelf.list(NovelReader.cacheDirectory(), second.titles, second.positions, second.bookId, () -> {});
        var firstEntry = entries.stream().filter(e -> e.id().equals(firstId)).findFirst().orElseThrow();
        var secondEntry = entries.stream().filter(e -> e.id().equals(secondId)).findFirst().orElseThrow();
        app.invokeAndWait(() -> reader.openBook(firstEntry, null));
        awaitBook(app, reader);
        app.invokeAndWait(() -> require(reader.position().equals(new ReadingWindow.Position(1, 3)), "switch A-B-A restores exact A offset"));
        app.invokeAndWait(() -> { reader.setEnabled(false); reader.openBook(secondEntry, null); });
        awaitBook(app, reader);
        app.invokeAndWait(() -> require(reader.isEnabled() && reader.position().equals(new ReadingWindow.Position(1, 2)),
                "switch B restores its own offset, opens display and needs no source TXT"));
        app.invokeAndWait(() -> reader.openBook(firstEntry, null));
        awaitBook(app, reader);
    }

    private static void awaitBook(Application app, NovelReader reader) throws Exception {
        long deadline = System.nanoTime() + 30_000_000_000L;
        boolean[] ready = {false};
        while (!ready[0] && System.nanoTime() < deadline) {
            Thread.sleep(100);
            app.invokeAndWait(() -> ready[0] = reader.hasBook());
        }
        require(ready[0], "background shelf switch completes");
    }

    private static void guiTest(Application app, NovelReader reader) throws Exception {
        javax.swing.JFrame[] frame = new javax.swing.JFrame[1];
        Editor[] editor = new Editor[1];
        javax.swing.JTextField[] focusButton = new javax.swing.JTextField[1];
        String source = "package demo\n\nclass Recorder {\n    fun startRecording() {\n        prepareAudio()\n        recorder.start()\n    }\n}\n";
        app.invokeAndWait(() -> {
            reader.turn(-1000000);
            reader.setIntervalSeconds(8);
            reader.setEnabled(true);
            reader.setDisplayLines(1);
            if (!reader.isPlaying()) reader.toggle();
            editor[0] = EditorFactory.getInstance().createEditor(
                    EditorFactory.getInstance().createDocument(source), null, EditorKind.MAIN_EDITOR);
            frame[0] = new javax.swing.JFrame("Novel Inlay — isolated Android Studio editor test");
            frame[0].add(editor[0].getComponent());
            focusButton[0] = new javax.swing.JTextField("Focus outside editor (test)");
            frame[0].add(focusButton[0], java.awt.BorderLayout.SOUTH);
            frame[0].setSize(920, 540);
            frame[0].setLocationRelativeTo(null);
            frame[0].setVisible(true);
            java.awt.Desktop.getDesktop().requestForeground(true);
            frame[0].toFront();
            editor[0].getCaretModel().moveToOffset(source.indexOf("prepareAudio"));
            editor[0].getContentComponent().requestFocusInWindow();
        });
        Thread.sleep(2000);
        app.invokeAndWait(() -> {
            require(app.isActive(), "GUI application active");
            require(editor[0].getContentComponent().hasFocus(), "editor has focus");
            require(!editor[0].getInlayModel().getBlockElementsInRange(0, source.length()).isEmpty(), "timer creates visible inlay");
            editor[0].getCaretModel().moveToOffset(source.indexOf("recorder.start"));
        });
        Thread.sleep(1000);
        app.invokeAndWait(() -> {
            var inlays = editor[0].getInlayModel().getBlockElementsInRange(0, source.length());
            require(inlays.size() == 1 && inlays.getFirst().getOffset() == source.indexOf("recorder.start"), "timer follows moved caret");
            require(editor[0].getScrollingModel().getVisibleArea().contains(inlays.getFirst().getBounds()), "whole inlay visible");
            var component = editor[0].getComponent();
            var image = new java.awt.image.BufferedImage(component.getWidth(), component.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            component.paint(graphics);
            graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", Path.of(System.getProperty("novel.test.preview")).toFile()); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
        });
        long deadline = System.nanoTime() + 30_000_000_000L;
        boolean[] advanced = {false};
        while (!advanced[0] && System.nanoTime() < deadline) {
            Thread.sleep(200);
            app.invokeAndWait(() -> advanced[0] = reader.page() == 1);
        }
        app.invokeAndWait(() -> {
            require(reader.page() == 1, "real timer advances after 8 focused seconds (active="
                    + app.isActive() + ", focus=" + editor[0].getContentComponent().hasFocus() + ", page=" + reader.page() + ")");
            reader.toggle();
        });
        Thread.sleep(8500);
        app.invokeAndWait(() -> {
            require(reader.page() == 1, "pause stops automatic advance");
            reader.toggle();
            focusButton[0].requestFocusInWindow();
        });
        Thread.sleep(500);
        app.invokeAndWait(() -> require(focusButton[0].hasFocus(), "test focus transfer succeeded"));
        Thread.sleep(8500);
        app.invokeAndWait(() -> {
            require(focusButton[0].hasFocus(), "test focus moved outside editor");
            require(reader.page() == 1, "no progress while editor unfocused (page=" + reader.page() + ")");
            require(editor[0].getDocument().getText().equals(source), "GUI session leaves code intact");
            reader.dispose();
            EditorFactory.getInstance().releaseEditor(editor[0]);
            frame[0].dispose();
        });
    }
    private static com.intellij.openapi.editor.event.EditorMouseEvent press(Editor editor, Inlay<?> inlay, int button, int count) {
        return press(editor, inlay, button, count, 10);
    }
    private static com.intellij.openapi.editor.event.EditorMouseEvent press(Editor editor, Inlay<?> inlay, int button, int count, int y) {
        var mouse = new java.awt.event.MouseEvent(editor.getContentComponent(), java.awt.event.MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(), 0, 10, y, count, button == 3, button);
        return new com.intellij.openapi.editor.event.EditorMouseEvent(editor, mouse,
                com.intellij.openapi.editor.event.EditorMouseEventArea.EDITING_AREA,
                editor.getCaretModel().getOffset(), editor.getCaretModel().getLogicalPosition(),
                editor.getCaretModel().getVisualPosition(), false, null, inlay, null);
    }
    private static com.intellij.openapi.editor.event.EditorMouseEvent release(Editor editor, Inlay<?> inlay, int button) {
        var mouse = new java.awt.event.MouseEvent(editor.getContentComponent(), java.awt.event.MouseEvent.MOUSE_RELEASED,
                System.currentTimeMillis(), 0, 10, 10, 1, button == 3, button);
        return new com.intellij.openapi.editor.event.EditorMouseEvent(editor, mouse,
                com.intellij.openapi.editor.event.EditorMouseEventArea.EDITING_AREA,
                editor.getCaretModel().getOffset(), editor.getCaretModel().getLogicalPosition(),
                editor.getCaretModel().getVisualPosition(), false, null, inlay, null);
    }
    private static void require(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        System.out.println("PASS: " + label);
    }
}
