package dev.novelinlay;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.fileChooser.*;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.progress.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.io.IOException;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import java.nio.file.Path;

public final class ReaderActions {
    public static final class ZlibLogin extends DumbAwareAction {
        @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void update(AnActionEvent e) {
            e.getPresentation().setEnabled(!NovelReader.getInstance().isLoading());
        }
        @Override public void actionPerformed(AnActionEvent e) {
            if (NovelReader.getInstance().isLoading()) return;
            ZlibLoginDialog.authenticate(e.getProject(), null);
        }
    }

    public static final class Search extends DumbAwareAction {
        private boolean searching;
        @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void update(AnActionEvent e) {
            e.getPresentation().setEnabled(!searching && !NovelReader.getInstance().isLoading());
        }
        @Override public void actionPerformed(AnActionEvent e) {
            if (searching || NovelReader.getInstance().isLoading()) return;
            var project = e.getProject();
            var reader = NovelReader.getInstance();
            searching = true;
            new Task.Backgroundable(project, "检查 Z-Library 登录状态", true) {
                ZlibSource.Session session;
                @Override public void run(ProgressIndicator indicator) {
                    session = ZlibCredentials.loadSession(reader.getZlibDomain());
                }
                @Override public void onFinished() { searching = false; }
                @Override public void onSuccess() {
                    if (project != null && project.isDisposed()) return;
                    if (session == null) {
                        ZlibLoginDialog.authenticate(project, () -> openSearchAfterLogin(project));
                    } else {
                        runSearchDialog(project, session);
                    }
                }
            }.queue();
        }

        private void openSearchAfterLogin(Project project) {
            if (project != null && project.isDisposed()) return;
            new Task.Backgroundable(project, "读取 Z-Library 会话", true) {
                ZlibSource.Session session;
                @Override public void run(ProgressIndicator indicator) {
                    session = ZlibCredentials.loadSession(NovelReader.getInstance().getZlibDomain());
                }
                @Override public void onSuccess() {
                    if (session != null && (project == null || !project.isDisposed())) {
                        runSearchDialog(project, session);
                    }
                }
            }.queue();
        }

        private void runSearchDialog(Project project, ZlibSource.Session initialSession) {
            var reader = NovelReader.getInstance();
            var dialog = new SearchDialog(project, initialSession, reader.getZlibAccount());
            if (dialog.showAndGet() && dialog.selectedBook() != null && dialog.currentSession() != null) {
                if (reader.isLoading()) {
                    Messages.showInfoMessage(project, "已有书籍正在导入，请完成后再下载。", "搜索 Z-Library");
                } else {
                    reader.importZlibBook(dialog.currentSession(), dialog.selectedBook(), project);
                }
            }
        }
    }

    static final class SearchDialog extends DialogWrapper {
        final JBTextField query = new JBTextField(30);
        final ComboBox<String> format = new ComboBox<>(
                new String[]{"全部格式", "EPUB", "TXT", "MOBI", "AZW3", "FB2", "RTF"});
        private final Project project;
        private ZlibSource.Session session;
        private String account;
        private final JLabel accountLabel = new JLabel();
        private final JLabel statusLabel = new JLabel("支持纯文本电子书（EPUB / TXT / MOBI / AZW3 / FB2 / RTF）；不支持 PDF / DJVU 或带 DRM 书籍。");
        private final JButton searchButton = new JButton("搜索");
        private final DefaultListModel<ZlibSource.SearchResult> resultModel = new DefaultListModel<>();
        private final JBList<ZlibSource.SearchResult> resultList = new JBList<>(resultModel);
        private boolean searching;

        SearchDialog(Project project) {
            this(project, new ZlibSource.Session(NovelReader.getInstance().getZlibDomain(), "", ""),
                    NovelReader.getInstance().getZlibAccount());
        }

        SearchDialog(Project project, ZlibSource.Session session, String account) {
            super(project);
            this.project = project;
            this.session = session;
            this.account = account == null ? "" : account;
            setTitle("搜索并下载 Z-Library 书籍");
            setOKButtonText("下载并阅读");
            setCancelButtonText("关闭");
            init();
            setOKActionEnabled(false);
            updateAccountHeader();
        }

        @Override protected JComponent createCenterPanel() {
            var root = new JPanel(new BorderLayout(0, JBUI.scale(10)));
            root.setPreferredSize(new Dimension(JBUI.scale(680), JBUI.scale(440)));
            root.setBorder(JBUI.Borders.empty(4, 2));

            var top = new JPanel(new GridBagLayout());
            var accountBar = new JPanel(new BorderLayout(JBUI.scale(8), 0));
            accountLabel.setForeground(UIUtil.getContextHelpForeground());
            accountLabel.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
            accountBar.add(accountLabel, BorderLayout.CENTER);
            var switchBtn = new JButton("切换账号…");
            switchBtn.addActionListener(e -> switchAccount());
            accountBar.add(switchBtn, BorderLayout.EAST);

            var topRow = new GridBagConstraints();
            topRow.gridx = 0; topRow.gridy = 0; topRow.gridwidth = 3;
            topRow.weightx = 1.0; topRow.fill = GridBagConstraints.HORIZONTAL;
            topRow.insets = JBUI.insetsBottom(8);
            top.add(accountBar, topRow);

            query.getEmptyText().setText("输入书名、作者或 ISBN，按回车搜索…");
            query.addActionListener(e -> performSearch());
            var qc = new GridBagConstraints();
            qc.gridx = 0; qc.gridy = 1; qc.weightx = 1.0; qc.fill = GridBagConstraints.HORIZONTAL;
            qc.insets = JBUI.insetsRight(6);
            top.add(query, qc);

            var fc = new GridBagConstraints();
            fc.gridx = 1; fc.gridy = 1;
            fc.insets = JBUI.insetsRight(6);
            top.add(format, fc);

            searchButton.addActionListener(e -> performSearch());
            var bc = new GridBagConstraints();
            bc.gridx = 2; bc.gridy = 1;
            top.add(searchButton, bc);
            root.add(top, BorderLayout.NORTH);

            resultList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            resultList.setCellRenderer(new ResultRenderer());
            resultList.getEmptyText().setText("输入关键词后点击“搜索”");
            resultList.addListSelectionListener(e -> {
                if (!e.getValueIsAdjusting()) setOKActionEnabled(!searching && resultList.getSelectedValue() != null);
            });
            resultList.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e) && selectedBook() != null) {
                        doOKAction();
                    }
                }
            });
            var scroll = new JBScrollPane(resultList);
            scroll.setBorder(JBUI.Borders.customLine(JBColor.border(), 1));
            root.add(scroll, BorderLayout.CENTER);

            statusLabel.setForeground(UIUtil.getContextHelpForeground());
            statusLabel.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
            root.add(statusLabel, BorderLayout.SOUTH);
            return root;
        }

        private void updateAccountHeader() {
            String who = account.isEmpty() ? "已配置凭据" : account;
            String domain = session == null || session.domain().isBlank() ? ZlibSource.DEFAULT_DOMAIN : session.domain();
            accountLabel.setText("当前账号：" + who + "  @  " + domain);
        }

        private void switchAccount() {
            ZlibLoginDialog.authenticate(project, () -> {
                var reader = NovelReader.getInstance();
                new Task.Backgroundable(project, "读取 Z-Library 会话", false) {
                    ZlibSource.Session updated;
                    @Override public void run(ProgressIndicator indicator) {
                        updated = ZlibCredentials.loadSession(reader.getZlibDomain());
                    }
                    @Override public void onSuccess() {
                        if (isDisposed() || updated == null) return;
                        session = updated;
                        account = reader.getZlibAccount();
                        updateAccountHeader();
                    }
                }.queue();
            });
        }

        private void performSearch() {
            if (searching) return;
            String text = query.getText().strip();
            try {
                ZlibSource.validateSearchQuery(text);
            } catch (IllegalArgumentException err) {
                setErrorText(err.getMessage(), query);
                return;
            }
            if (session == null || !session.isAuthenticated()) {
                setErrorText("请先登录 Z-Library 账号。");
                return;
            }
            setErrorText(null);
            searching = true;
            searchButton.setEnabled(false);
            setOKActionEnabled(false);
            statusLabel.setText("正在搜索 Z-Library：" + text + "…");
            List<String> formats = selectedExtensions();

            new Task.Backgroundable(project, "搜索 Z-Library：" + text, true) {
                List<ZlibSource.SearchResult> results;
                @Override public void run(ProgressIndicator indicator) {
                    try { results = ZlibSource.search(session, text, formats, 50, indicator::checkCanceled); }
                    catch (IOException error) { throw new IllegalArgumentException(error.getMessage(), error); }
                }
                @Override public void onFinished() {
                    searching = false;
                    if (!isDisposed()) {
                        searchButton.setEnabled(true);
                        setOKActionEnabled(resultList.getSelectedValue() != null);
                    }
                }
                @Override public void onSuccess() {
                    if (isDisposed()) return;
                    resultModel.clear();
                    for (var item : results) resultModel.addElement(item);
                    if (results.isEmpty()) {
                        resultList.getEmptyText().setText("未找到支持格式（EPUB / TXT / MOBI / AZW3 / FB2 / RTF）的书籍");
                        statusLabel.setText("未找到匹配书籍，请更换关键词或切换“全部格式”。");
                    } else {
                        resultList.setSelectedIndex(0);
                        statusLabel.setText("找到 " + results.size() + " 本书籍，选中后点击“下载并阅读”或双击条目。");
                        resultList.requestFocusInWindow();
                    }
                    setOKActionEnabled(!results.isEmpty());
                }
                @Override public void onThrowable(Throwable error) {
                    if (!isDisposed()) {
                        statusLabel.setText("搜索失败：" + error.getMessage());
                        setErrorText("搜索失败：" + error.getMessage());
                    }
                }
            }.queue();
        }

        ZlibSource.SearchResult selectedBook() { return resultList.getSelectedValue(); }
        ZlibSource.Session currentSession() { return session; }

        List<String> selectedExtensions() {
            int idx = format.getSelectedIndex();
            if (idx <= 0) return BookImporter.ZLIB_FORMATS;
            return List.of(((String) format.getSelectedItem()).toLowerCase(Locale.ROOT));
        }

        @Override public JComponent getPreferredFocusedComponent() { return query; }
        @Override protected ValidationInfo doValidate() {
            try { ZlibSource.validateSearchQuery(query.getText()); return null; }
            catch (IllegalArgumentException error) { return new ValidationInfo(error.getMessage(), query); }
        }

        private static final class ResultRenderer implements ListCellRenderer<ZlibSource.SearchResult> {
            private final JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(2)));
            private final JLabel titleLabel = new JLabel();
            private final JLabel metaLabel = new JLabel();

            ResultRenderer() {
                panel.setBorder(JBUI.Borders.empty(6, 10));
                titleLabel.setFont(UIUtil.getLabelFont().deriveFont(Font.BOLD));
                metaLabel.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
                panel.add(titleLabel, BorderLayout.NORTH);
                panel.add(metaLabel, BorderLayout.SOUTH);
            }

            @Override public Component getListCellRendererComponent(JList<? extends ZlibSource.SearchResult> list,
                                                                  ZlibSource.SearchResult value, int index,
                                                                  boolean isSelected, boolean cellHasFocus) {
                titleLabel.setText("《" + value.title() + "》");
                var meta = new ArrayList<String>();
                meta.add(value.author().isEmpty() ? "作者未知" : value.author());
                if (!value.extension().isEmpty()) meta.add(value.extension().toUpperCase(Locale.ROOT));
                if (!value.filesizeString().isEmpty()) meta.add(value.filesizeString());
                if (!value.year().isEmpty()) meta.add(value.year());
                if (!value.language().isEmpty()) meta.add(value.language());
                metaLabel.setText(String.join("  ·  ", meta));
                panel.setToolTipText(value.toString());
                panel.setBackground(isSelected ? list.getSelectionBackground() : list.getBackground());
                titleLabel.setForeground(isSelected ? list.getSelectionForeground() : list.getForeground());
                metaLabel.setForeground(isSelected ? list.getSelectionForeground() : UIUtil.getContextHelpForeground());
                panel.setOpaque(true);
                return panel;
            }
        }
    }

    public static final class Bookshelf extends DumbAwareAction {
        private boolean scanning;
        @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void update(AnActionEvent e) {
            e.getPresentation().setEnabled(!scanning && !NovelReader.getInstance().isLoading());
        }
        @Override public void actionPerformed(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            if (scanning || reader.isLoading()) return;
            var project = e.getProject();
            var state = reader.getState();
            scanning = true;
            new Task.Backgroundable(project, "加载书架", true) {
                List<NovelShelf.Entry> entries;
                @Override public void run(ProgressIndicator indicator) {
                    try {
                        entries = NovelShelf.list(NovelReader.cacheDirectory(), state.titles, state.positions,
                                state.bookId, indicator::checkCanceled);
                    } catch (IOException error) { throw new IllegalArgumentException(error.getMessage(), error); }
                }
                @Override public void onFinished() { scanning = false; }
                @Override public void onSuccess() {
                    if (project != null && project.isDisposed()) return;
                    if (entries.isEmpty()) {
                        Messages.showInfoMessage(project, "书架还是空的，请先导入本地书籍或通过 Z-Library 搜索下载。", "我的书架");
                        return;
                    }
                    var dialog = new BookshelfDialog(project, entries);
                    if (dialog.showAndGet() && dialog.selectedEntry() != null) {
                        if (reader.isLoading()) Messages.showInfoMessage(project, "已有小说正在导入，请稍后再切换。", "我的书架");
                        else reader.openBook(dialog.selectedEntry(), project);
                    }
                }
                @Override public void onThrowable(Throwable error) {
                    if (project == null || !project.isDisposed()) Messages.showErrorDialog(project,
                            "无法加载书架，原有小说和进度未改变。\n" + error.getMessage(), "我的书架");
                }
            }.queue();
        }
    }

    public static final class Import extends DumbAwareAction {
        @Override public void actionPerformed(AnActionEvent e) {
            var descriptor = new FileChooserDescriptor(true, false, false, true, false, false)
                    .withFileFilter(file -> BookImporter.isSupportedLocalFile(file.getName()));
            descriptor.setTitle("导入本地书籍（TXT / EPUB / MOBI / AZW3 / FB2 / RTF）");
            FileChooser.chooseFile(descriptor, e.getProject(), null, file -> {
                Path path = Path.of(file.getPath());
                if ("txt".equalsIgnoreCase(file.getExtension())) {
                    var dialog = new TxtImportDialog(e.getProject(), path);
                    if (dialog.showAndGet()) NovelReader.getInstance().importFile(path, e.getProject(), dialog.selectedEncoding());
                } else {
                    NovelReader.getInstance().importFile(path, e.getProject());
                }
            });
        }
    }

    public abstract static class ReadingAction extends DumbAwareAction {
        @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void update(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            e.getPresentation().setEnabled(reader.hasBook() && reader.isEnabled());
        }
    }

    public static final class Visibility extends DumbAwareAction {
        @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void actionPerformed(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            reader.setEnabled(!reader.isEnabled());
        }
        @Override public void update(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            e.getPresentation().setEnabled(reader.hasBook());
            e.getPresentation().setText(reader.isEnabled() ? "关闭小说显示" : "开启小说显示");
        }
    }

    public static final class DisplayLines extends DumbAwareAction {
        @Override public void actionPerformed(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            String value = Messages.showInputDialog(e.getProject(), "一次显示几行小说正文？请输入 1–10 的整数。\n另有一行进度提示。",
                    "设置显示行数", Messages.getQuestionIcon(), Integer.toString(reader.getDisplayLines()), new InputValidator() {
                        @Override public boolean checkInput(String input) {
                            String value = input.trim();
                            return value.matches("[0-9]{1,2}") && NovelReader.validDisplayLines(Integer.parseInt(value));
                        }
                        @Override public boolean canClose(String input) { return checkInput(input); }
                    });
            if (value != null) reader.setDisplayLines(Integer.parseInt(value.trim()));
        }
    }

    public static final class Toggle extends ReadingAction {
        @Override public void actionPerformed(AnActionEvent e) { NovelReader.getInstance().toggle(); }
        @Override public void update(AnActionEvent e) {
            super.update(e);
            e.getPresentation().setText(NovelReader.getInstance().isPlaying() ? "切换为手动翻段（点击小说）" : "开启自动翻段");
        }
    }

    public static final class Interval extends DumbAwareAction {
        @Override public void actionPerformed(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            String value = Messages.showInputDialog(e.getProject(), "每隔多少秒显示下一段？请输入 1–3600 的整数。",
                    "设置翻段间隔", Messages.getQuestionIcon(), Integer.toString(reader.getIntervalSeconds()), new InputValidator() {
                        @Override public boolean checkInput(String input) {
                            String value = input.trim();
                            return value.matches("[0-9]{1,4}") && NovelReader.validInterval(Integer.parseInt(value));
                        }
                        @Override public boolean canClose(String input) { return checkInput(input); }
                    });
            if (value != null) reader.setIntervalSeconds(Integer.parseInt(value.trim()));
        }
    }

    public static final class Previous extends ReadingAction {
        @Override public void actionPerformed(AnActionEvent e) { NovelReader.getInstance().turn(-1); }
    }

    public static final class Chapters extends ReadingAction {
        @Override public void actionPerformed(AnActionEvent e) {
            var reader = NovelReader.getInstance();
            var book = reader.currentBook();
            if (book == null) return;
            if (book.chapters().isEmpty()) {
                Messages.showInfoMessage(e.getProject(),
                        "未识别到章节标题。支持独占一行的“第一章”“第 123 章”“Chapter 1”等标题。\n仍会自动记住当前阅读位置，无需从头翻。",
                        "选择章节");
                return;
            }
            var selected = book.chapters().getFirst();
            for (var chapter : book.chapters()) {
                if (chapter.page() > reader.page()) break;
                selected = chapter;
            }
            JBPopupFactory.getInstance().createPopupChooserBuilder(book.chapters())
                    .setTitle("选择章节（输入章节号或标题筛选）")
                    .setNamerForFiltering(NovelBook.Chapter::title)
                    .setSelectedValue(selected, true)
                    .setItemChosenCallback(chapter -> reader.selectChapter(book.id(), book.chapters().indexOf(chapter)))
                    .createPopup().showInFocusCenter();
        }
    }

    public static final class Next extends ReadingAction {
        @Override public void actionPerformed(AnActionEvent e) { NovelReader.getInstance().turn(1); }
    }
}
