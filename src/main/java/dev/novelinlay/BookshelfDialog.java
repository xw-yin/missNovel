package dev.novelinlay;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Bookshelf management dialog supporting live filtering, switching, and deletion. */
final class BookshelfDialog extends DialogWrapper {
    private final Project project;
    private final List<NovelShelf.Entry> allEntries;
    private final DefaultListModel<NovelShelf.Entry> listModel = new DefaultListModel<>();
    final JBList<NovelShelf.Entry> list = new JBList<>(listModel);
    final JBTextField filterField = new JBTextField();
    private final JLabel countLabel = new JLabel();
    private Action deleteAction;
    private boolean deleting;

    BookshelfDialog(Project project, List<NovelShelf.Entry> entries) {
        super(project);
        this.project = project;
        this.allEntries = new ArrayList<>(entries);
        setTitle("我的书架");
        setOKButtonText("打开阅读");
        setCancelButtonText("关闭");
        init();
        setupListeners();
        applyFilter();
        updateControls();
    }

    @Override protected JComponent createCenterPanel() {
        var root = new JPanel(new BorderLayout(0, JBUI.scale(10)));
        root.setPreferredSize(new Dimension(JBUI.scale(580), JBUI.scale(400)));
        root.setBorder(JBUI.Borders.empty(4, 2));

        var topBar = new JPanel(new BorderLayout(JBUI.scale(10), 0));
        filterField.getEmptyText().setText("输入书名实时筛选…");
        topBar.add(filterField, BorderLayout.CENTER);
        countLabel.setForeground(UIUtil.getContextHelpForeground());
        countLabel.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
        topBar.add(countLabel, BorderLayout.EAST);
        root.add(topBar, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new EntryRenderer());
        list.getEmptyText().setText("书架中暂无匹配的书籍");
        var scroll = new JBScrollPane(list);
        scroll.setBorder(JBUI.Borders.customLine(JBColor.border(), 1));
        root.add(scroll, BorderLayout.CENTER);

        var hint = new JLabel("双击书目可直接打开；选中后按 Delete 键或点击左下角“删除所选”可移除缓存。");
        hint.setForeground(UIUtil.getContextHelpForeground());
        hint.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
        root.add(hint, BorderLayout.SOUTH);
        return root;
    }

    @Override protected Action[] createLeftSideActions() {
        deleteAction = new DialogWrapperAction("删除所选") {
            @Override protected void doAction(ActionEvent e) {
                deleteSelected();
            }
        };
        deleteAction.setEnabled(false);
        return new Action[] { deleteAction };
    }

    private void setupListeners() {
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { applyFilter(); }
        });
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateControls();
        });
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e) && selectedEntry() != null) {
                    doOKAction();
                }
            }
        });
        list.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if ((e.getKeyCode() == KeyEvent.VK_DELETE || e.getKeyCode() == KeyEvent.VK_BACK_SPACE)
                        && selectedEntry() != null) {
                    deleteSelected();
                }
            }
        });
    }

    private void applyFilter() {
        String selectedId = selectedEntry() != null ? selectedEntry().id() : null;
        String needle = filterField.getText().strip().toLowerCase(Locale.ROOT);
        listModel.clear();
        int restoreIndex = -1;
        for (var entry : allEntries) {
            if (needle.isEmpty() || entry.title().toLowerCase(Locale.ROOT).contains(needle)) {
                if (entry.id().equals(selectedId)) restoreIndex = listModel.size();
                listModel.addElement(entry);
            }
        }
        if (restoreIndex >= 0) list.setSelectedIndex(restoreIndex);
        else if (!listModel.isEmpty()) list.setSelectedIndex(0);
        if (allEntries.size() == listModel.size()) {
            countLabel.setText("共 " + allEntries.size() + " 本");
        } else {
            countLabel.setText("显示 " + listModel.size() + " / " + allEntries.size() + " 本");
        }
        updateControls();
    }

    private void updateControls() {
        boolean hasSelection = !deleting && selectedEntry() != null;
        setOKActionEnabled(hasSelection);
        if (deleteAction != null) deleteAction.setEnabled(hasSelection);
    }

    NovelShelf.Entry selectedEntry() {
        return list.getSelectedValue();
    }

    @Override public JComponent getPreferredFocusedComponent() {
        return allEntries.isEmpty() ? filterField : list;
    }

    private void deleteSelected() {
        NovelShelf.Entry target = selectedEntry();
        if (target == null || deleting) return;
        int confirm = Messages.showYesNoDialog(
                project,
                "确定从书架删除《" + target.title() + "》吗？\n将同时移除本地缓存与阅读进度（不影响计算机上的原始文件）。",
                "删除书籍",
                "删除",
                "取消",
                Messages.getWarningIcon());
        if (confirm != Messages.YES) return;

        deleting = true;
        updateControls();
        new Task.Backgroundable(project, "正在删除书籍：" + target.title(), false) {
            @Override public void run(ProgressIndicator indicator) {
                try {
                    NovelReader.getInstance().deleteBook(target.id());
                } catch (IOException error) {
                    throw new IllegalArgumentException(error.getMessage(), error);
                }
            }

            @Override public void onSuccess() {
                deleting = false;
                if (isDisposed()) return;
                allEntries.removeIf(e -> e.id().equals(target.id()));
                applyFilter();
            }

            @Override public void onThrowable(Throwable error) {
                deleting = false;
                if (!isDisposed()) {
                    updateControls();
                    Messages.showErrorDialog(project, "删除失败：\n" + error.getMessage(), "我的书架");
                }
            }
        }.queue();
    }

    private static final class EntryRenderer implements ListCellRenderer<NovelShelf.Entry> {
        private final JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(2)));
        private final JLabel titleLabel = new JLabel();
        private final JLabel metaLabel = new JLabel();

        EntryRenderer() {
            panel.setBorder(JBUI.Borders.empty(7, 10));
            titleLabel.setFont(UIUtil.getLabelFont().deriveFont(Font.BOLD));
            metaLabel.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
            panel.add(titleLabel, BorderLayout.NORTH);
            panel.add(metaLabel, BorderLayout.SOUTH);
        }

        @Override public Component getListCellRendererComponent(JList<? extends NovelShelf.Entry> list,
                                                              NovelShelf.Entry value, int index,
                                                              boolean isSelected, boolean cellHasFocus) {
            String badge = value.current() ? "  [正在阅读]" : "";
            titleLabel.setText("《" + value.title() + "》" + badge);
            metaLabel.setText("阅读进度：第 " + (value.page() + 1) + " 段");
            panel.setToolTipText(value.title());
            panel.setBackground(isSelected ? list.getSelectionBackground() : list.getBackground());
            titleLabel.setForeground(isSelected ? list.getSelectionForeground() : list.getForeground());
            metaLabel.setForeground(isSelected ? list.getSelectionForeground() : UIUtil.getContextHelpForeground());
            panel.setOpaque(true);
            return panel;
        }
    }
}
