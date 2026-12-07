package dev.novelinlay;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import javax.swing.*;
import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.concurrent.*;

/** Validate the complete file in the background; only show a bounded excerpt on the EDT. */
final class TxtImportDialog extends DialogWrapper {
    final JComboBox<String> encoding = new JComboBox<>(TextEncoding.CHOICES);
    final JTextArea preview = new JTextArea(14, 64);
    final JLabel status = new JLabel("正在读取…");
    private final Path path;
    private SwingWorker<TextEncoding.Decoded, Void> worker;
    private String selectedEncoding;
    private boolean closed;

    TxtImportDialog(Project project, Path path) {
        super(project, true);
        this.path = path;
        setTitle("导入 TXT 小说 · 编码预览");
        setOKButtonText("导入");
        preview.setEditable(false);
        preview.setLineWrap(true);
        preview.setWrapStyleWord(true);
        init();
        encoding.addActionListener(event -> refresh());
        refresh();
    }
    @Override protected JComponent createCenterPanel() {
        var panel = new JPanel(new BorderLayout(8, 8));
        var top = new JPanel(new BorderLayout(8, 8));
        var label = new JLabel("文件编码"); label.setLabelFor(encoding);
        top.add(label, BorderLayout.WEST); top.add(encoding, BorderLayout.CENTER);
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(preview), BorderLayout.CENTER);
        var bottom = new JPanel(new java.awt.GridLayout(2, 1));
        bottom.add(status);
        bottom.add(new JLabel("若预览乱码，请切换 GB18030（简体）、Big5（繁体）或 UTF-16；最多 20 MiB。"));
        panel.add(bottom, BorderLayout.SOUTH);
        return panel;
    }
    @Override public JComponent getPreferredFocusedComponent() { return encoding; }
    @Override protected ValidationInfo doValidate() {
        return selectedEncoding == null ? new ValidationInfo("请等待有效预览，或切换文件编码。", encoding) : null;
    }
    String selectedEncoding() { return selectedEncoding; }
    private void refresh() {
        if (worker != null) worker.cancel(true);
        selectedEncoding = null;
        setOKActionEnabled(false);
        status.setText("正在读取并验证完整文件…"); preview.setText("");
        String choice = (String) encoding.getSelectedItem();
        worker = new SwingWorker<>() {
            @Override protected TextEncoding.Decoded doInBackground() throws Exception {
                byte[] bytes = NovelBook.readBytes(path, () -> {
                    if (isCancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                });
                if (isCancelled()) throw new CancellationException();
                var decoded = TextEncoding.decode(bytes, choice);
                if (isCancelled()) throw new CancellationException();
                NovelBook.fromText(decoded.text()); // Also reject empty / over-limit converted text.
                String excerpt = decoded.text();
                int end = excerpt.offsetByCodePoints(0, Math.min(4000, excerpt.codePointCount(0, excerpt.length())));
                return new TextEncoding.Decoded(excerpt.substring(0, end) + (end < excerpt.length() ? "\n…（仅预览开头）" : ""), decoded.charset());
            }
            @Override protected void done() {
                if (closed || worker != this || isCancelled()) return;
                try {
                    var result = get();
                    preview.setText(result.text()); preview.setCaretPosition(0);
                    selectedEncoding = result.charset();
                    status.setText("当前编码：" + result.charset() + "。请确认文字显示正常。");
                    setOKActionEnabled(true);
                } catch (CancellationException ignored) {
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    status.setText("无法使用当前编码导入");
                    preview.setText(e.getCause().getMessage());
                }
            }
        };
        worker.execute();
    }
    @Override protected void dispose() {
        closed = true;
        if (worker != null) worker.cancel(true);
        super.dispose();
    }
}
