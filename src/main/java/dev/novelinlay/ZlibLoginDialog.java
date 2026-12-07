package dev.novelinlay;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.io.IOException;
import javax.swing.*;

/** Dialog and background authentication/verification flow for Z-Library accounts. */
final class ZlibLoginDialog extends DialogWrapper {
    final ComboBox<String> domainBox;
    final JBTabbedPane tabs = new JBTabbedPane();
    final JBTextField emailField = new JBTextField(26);
    final JPasswordField passwordField = new JPasswordField(26);
    final JBTextField userIdField = new JBTextField(26);
    final JPasswordField userKeyField = new JPasswordField(26);
    final JBTextField cookieField = new JBTextField(26);
    private final Project project;
    private final String currentAccount;

    ZlibLoginDialog(Project project, String currentDomain, String currentAccount) {
        super(project);
        this.project = project;
        this.currentAccount = currentAccount == null ? "" : currentAccount;
        domainBox = new ComboBox<>(ZlibSource.BUILTIN_DOMAINS.toArray(String[]::new));
        domainBox.setEditable(true);
        domainBox.setSelectedItem(currentDomain == null || currentDomain.isBlank()
                ? ZlibSource.DEFAULT_DOMAIN : currentDomain);
        setTitle("Z-Library 账号登录与校验");
        setOKButtonText("登录并校验");
        init();
    }

    @Override protected JComponent createCenterPanel() {
        var root = new JPanel(new BorderLayout(0, JBUI.scale(10)));
        root.setPreferredSize(new Dimension(JBUI.scale(520), JBUI.scale(310)));
        root.setBorder(JBUI.Borders.empty(4, 2));

        var header = new JPanel(new GridBagLayout());
        header.setBorder(JBUI.Borders.compound(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.emptyBottom(10)));
        String statusText = currentAccount.isEmpty()
                ? "当前状态：未登录（凭据仅加密保存在 IDE PasswordSafe）"
                : "当前账号：" + currentAccount;
        var statusLabel = new JLabel(statusText);
        if (currentAccount.isEmpty()) statusLabel.setForeground(UIUtil.getContextHelpForeground());
        addFullRow(header, 0, statusLabel, JBUI.insetsBottom(8));
        var domainLabel = new JLabel("镜像域名");
        domainLabel.setLabelFor(domainBox);
        addFormRow(header, 1, domainLabel, domainBox, JBUI.emptyInsets());
        root.add(header, BorderLayout.NORTH);

        var passwordPanel = new JPanel(new GridBagLayout());
        passwordPanel.setBorder(JBUI.Borders.empty(12, 8, 6, 8));
        var emailLabel = new JLabel("邮箱");
        emailLabel.setLabelFor(emailField);
        addFormRow(passwordPanel, 0, emailLabel, emailField, JBUI.insetsBottom(8));
        var pwdLabel = new JLabel("密码");
        pwdLabel.setLabelFor(passwordField);
        addFormRow(passwordPanel, 1, pwdLabel, passwordField, JBUI.insetsBottom(8));
        var pwdHint = new JLabel("仅用于换取临时会话 Key，不保存明文密码；校验通过后方可搜索。");
        pwdHint.setForeground(UIUtil.getContextHelpForeground());
        pwdHint.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
        addFullRow(passwordPanel, 2, pwdHint, JBUI.emptyInsets());
        addVerticalSpacer(passwordPanel, 3);
        tabs.addTab("邮箱密码登录", passwordPanel);

        var cookiePanel = new JPanel(new GridBagLayout());
        cookiePanel.setBorder(JBUI.Borders.empty(12, 8, 6, 8));
        var uidLabel = new JLabel("remix_userid");
        uidLabel.setLabelFor(userIdField);
        addFormRow(cookiePanel, 0, uidLabel, userIdField, JBUI.insetsBottom(8));
        var ukeyLabel = new JLabel("remix_userkey");
        ukeyLabel.setLabelFor(userKeyField);
        addFormRow(cookiePanel, 1, ukeyLabel, userKeyField, JBUI.insetsBottom(8));

        var pasteRow = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        cookieField.getEmptyText().setText("粘贴 Cookie 字符串或 cookies.txt 行");
        pasteRow.add(cookieField, BorderLayout.CENTER);
        var parseBtn = new JButton("解析 Cookie");
        parseBtn.addActionListener(e -> applyPastedCookie());
        pasteRow.add(parseBtn, BorderLayout.EAST);
        var cookieLabel = new JLabel("Cookie 提取");
        cookieLabel.setLabelFor(cookieField);
        addFormRow(cookiePanel, 2, cookieLabel, pasteRow, JBUI.insetsBottom(8));

        var cookieHint = new JLabel("若账号密码登录受限，可从浏览器复制 remix_userid 与 remix_userkey。");
        cookieHint.setForeground(UIUtil.getContextHelpForeground());
        cookieHint.setFont(UIUtil.getLabelFont(UIUtil.FontSize.SMALL));
        addFullRow(cookiePanel, 3, cookieHint, JBUI.emptyInsets());
        addVerticalSpacer(cookiePanel, 4);
        tabs.addTab("凭据 / Cookie 登录", cookiePanel);

        root.add(tabs, BorderLayout.CENTER);
        return root;
    }

    private static void addFormRow(JPanel panel, int row, JComponent label, JComponent field, java.awt.Insets insets) {
        var lc = new GridBagConstraints();
        lc.gridx = 0; lc.gridy = row;
        lc.anchor = GridBagConstraints.WEST;
        lc.insets = JBUI.insets(insets.top, insets.left, insets.bottom, JBUI.scale(10));
        panel.add(label, lc);

        var fc = new GridBagConstraints();
        fc.gridx = 1; fc.gridy = row;
        fc.weightx = 1.0;
        fc.fill = GridBagConstraints.HORIZONTAL;
        fc.insets = insets;
        panel.add(field, fc);
    }

    private static void addFullRow(JPanel panel, int row, JComponent component, java.awt.Insets insets) {
        var c = new GridBagConstraints();
        c.gridx = 0; c.gridy = row; c.gridwidth = 2;
        c.weightx = 1.0;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;
        c.insets = insets;
        panel.add(component, c);
    }

    private static void addVerticalSpacer(JPanel panel, int row) {
        var c = new GridBagConstraints();
        c.gridx = 0; c.gridy = row; c.gridwidth = 2;
        c.weighty = 1.0;
        c.fill = GridBagConstraints.BOTH;
        panel.add(Box.createVerticalGlue(), c);
    }

    @Override protected Action[] createLeftSideActions() {
        if (currentAccount.isEmpty()) return super.createLeftSideActions();
        var verifyAction = new DialogWrapperAction("校验当前凭据") {
            @Override protected void doAction(ActionEvent e) {
                String domain;
                try {
                    domain = ZlibSource.normalizeDomain(selectedDomain());
                } catch (IllegalArgumentException err) {
                    setErrorText(err.getMessage());
                    return;
                }
                close(CANCEL_EXIT_CODE);
                verifySaved(project, domain);
            }
        };
        var logoutAction = new DialogWrapperAction("退出登录") {
            @Override protected void doAction(ActionEvent e) {
                ApplicationManager.getApplication().executeOnPooledThread(ZlibCredentials::clear);
                NovelReader.getInstance().setZlibAccount(selectedDomainOrDefault(), "");
                close(CANCEL_EXIT_CODE);
                Messages.showInfoMessage(project, "已清除保存的 Z-Library 登录凭据。", "Z-Library 账号");
            }
        };
        return new Action[] { verifyAction, logoutAction };
    }

    private void applyPastedCookie() {
        try {
            var parsed = ZlibSource.parseCookies(cookieField.getText());
            userIdField.setText(parsed.get("remix_userid"));
            userKeyField.setText(parsed.get("remix_userkey"));
            setErrorText(null);
        } catch (IllegalArgumentException err) {
            setErrorText(err.getMessage());
        }
    }

    String selectedDomain() {
        Object item = domainBox.getEditor().getItem();
        return item == null ? "" : item.toString().strip();
    }

    private String selectedDomainOrDefault() {
        try { return ZlibSource.normalizeDomain(selectedDomain()); }
        catch (IllegalArgumentException e) { return NovelReader.getInstance().getZlibDomain(); }
    }

    @Override public JComponent getPreferredFocusedComponent() {
        return tabs.getSelectedIndex() == 0 ? emailField : userIdField;
    }

    @Override protected ValidationInfo doValidate() {
        try {
            ZlibSource.normalizeDomain(selectedDomain());
        } catch (IllegalArgumentException err) {
            return new ValidationInfo(err.getMessage(), domainBox);
        }
        if (tabs.getSelectedIndex() == 0) {
            if (emailField.getText().isBlank()) return new ValidationInfo("请输入邮箱。", emailField);
            if (passwordField.getPassword().length == 0) return new ValidationInfo("请输入密码。", passwordField);
        } else {
            if (userIdField.getText().isBlank() && !cookieField.getText().isBlank()) {
                try {
                    var parsed = ZlibSource.parseCookies(cookieField.getText());
                    userIdField.setText(parsed.get("remix_userid"));
                    userKeyField.setText(parsed.get("remix_userkey"));
                } catch (IllegalArgumentException err) {
                    return new ValidationInfo(err.getMessage(), cookieField);
                }
            }
            if (userIdField.getText().isBlank()) return new ValidationInfo("请输入 remix_userid。", userIdField);
            if (userKeyField.getPassword().length == 0) return new ValidationInfo("请输入 remix_userkey。", userKeyField);
        }
        return null;
    }

    static void authenticate(Project project, Runnable onAuthenticated) {
        var reader = NovelReader.getInstance();
        var dialog = new ZlibLoginDialog(project, reader.getZlibDomain(), reader.getZlibAccount());
        if (!dialog.showAndGet()) return;

        String domain = ZlibSource.normalizeDomain(dialog.selectedDomain());
        int tab = dialog.tabs.getSelectedIndex();
        String email = dialog.emailField.getText().strip();
        String password = new String(dialog.passwordField.getPassword());
        String userId = dialog.userIdField.getText().strip();
        String userKey = new String(dialog.userKeyField.getPassword()).strip();

        new Task.Backgroundable(project, "正在登录并校验 Z-Library 账号…", true) {
            ZlibSource.Session verifiedSession;
            ZlibSource.Profile profile;

            @Override public void run(ProgressIndicator indicator) {
                try {
                    ZlibSource.Session session = tab == 0
                            ? ZlibSource.login(domain, email, password, indicator::checkCanceled)
                            : new ZlibSource.Session(domain, userId, userKey);
                    ZlibSource.Profile checked = ZlibSource.verifySession(session, indicator::checkCanceled);
                    ZlibCredentials.save(session.userId(), session.userKey());
                    verifiedSession = session;
                    profile = checked;
                } catch (IOException err) {
                    throw new IllegalArgumentException(err.getMessage(), err);
                }
            }

            @Override public void onSuccess() {
                if (project != null && project.isDisposed()) return;
                reader.setZlibAccount(verifiedSession.domain(), profile.displayAccount());
                if (onAuthenticated != null) {
                    onAuthenticated.run();
                } else {
                    Messages.showInfoMessage(project,
                            "Z-Library 登录并校验成功！\n账号：" + profile.displayAccount()
                                    + "\n域名：" + verifiedSession.domain()
                                    + "\n" + profile.quotaText(),
                            "Z-Library 账号登录");
                }
            }

            @Override public void onThrowable(Throwable error) {
                if (project == null || !project.isDisposed()) {
                    Messages.showErrorDialog(project,
                            "Z-Library 登录或校验失败，原有登录状态未覆盖。\n" + error.getMessage(),
                            "Z-Library 账号登录");
                }
            }
        }.queue();
    }

    private static void verifySaved(Project project, String domain) {
        var reader = NovelReader.getInstance();
        new Task.Backgroundable(project, "正在校验 Z-Library 账号凭据…", true) {
            ZlibSource.Session session;
            ZlibSource.Profile profile;

            @Override public void run(ProgressIndicator indicator) {
                try {
                    session = ZlibCredentials.loadSession(domain);
                    if (session == null) throw new IllegalArgumentException("未找到已保存的凭据，请重新登录。");
                    profile = ZlibSource.verifySession(session, indicator::checkCanceled);
                } catch (IOException err) {
                    throw new IllegalArgumentException(err.getMessage(), err);
                }
            }

            @Override public void onSuccess() {
                if (project != null && project.isDisposed()) return;
                reader.setZlibAccount(session.domain(), profile.displayAccount());
                Messages.showInfoMessage(project,
                        "Z-Library 会话有效！\n账号：" + profile.displayAccount()
                                + "\n域名：" + session.domain()
                                + "\n" + profile.quotaText(),
                        "Z-Library 账号校验");
            }

            @Override public void onThrowable(Throwable error) {
                if (project == null || !project.isDisposed()) {
                    Messages.showErrorDialog(project,
                            "当前凭据校验失败，请重新登录或更换域名。\n" + error.getMessage(),
                            "Z-Library 账号校验");
                }
            }
        }.queue();
    }
}
