package com.forscherfreunde.hub.ui;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ButtonGroup;
import javax.swing.SwingConstants;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.UnaryOperator;

/**
 * Kleiner Dialog zum Benennen einer Datei. Prüft beim Tippen, sperrt „OK“ bei ungültigen Namen und
 * bietet einen korrigierten Vorschlag zum Übernehmen an („Mein Schwert“ → „mein_schwert“).
 */
public final class NameDialog {

    private NameDialog() { }

    /** Eine Auswahlmöglichkeit oberhalb des Namensfelds (z. B. „Block“ / „Item“). */
    public record Choice(String label, String description, Icons.Type icon) { }

    /** Ergebnis: gewählte Möglichkeit (Index, -1 ohne Auswahl) und Name. */
    public record Result(int choice, String name) { }

    /**
     * @param validator Fehlermeldung oder {@code null} wenn gültig
     * @param suggester Vorschlag für eine ungültige Eingabe (darf {@code null} liefern)
     * @return der eingegebene Name oder {@code null} bei Abbruch
     */
    public static String ask(Component parent, String title, String text, String initial, String suffix,
                             String rule, String okText, Function<String, String> validator,
                             UnaryOperator<String> suggester) {
        Result r = ask(parent, title, text, null, List.of(), 0, i -> initial, suffix, rule, okText,
                (i, n) -> validator.apply(n), suggester);
        return r == null ? null : r.name();
    }

    /**
     * Wie {@link #ask}, aber mit einer Frage und Auswahlknöpfen über dem Namensfeld. Wechselt die
     * Auswahl und steht noch der Vorschlag der alten Auswahl im Feld, wird er ersetzt.
     */
    public static Result ask(Component parent, String title, String text, String choiceQuestion,
                             List<Choice> choices, int initialChoice, IntFunction<String> initialName,
                             String suffix, String rule, String okText,
                             BiFunction<Integer, String, String> validator, UnaryOperator<String> suggester) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog d = new JDialog(owner, title, java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        Result[] result = {null};
        int[] choice = {choices.isEmpty() ? -1 : initialChoice};
        String initial = initialName.apply(choice[0]);

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.SURFACE);
        root.setBorder(BorderFactory.createEmptyBorder(22, 26, 20, 26));

        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        JLabel heading = Ui.label(title, Font.BOLD, 19f, Theme.TEXT);
        JLabel info = Ui.label(text, Font.PLAIN, 14f, Theme.MUTED);

        JTextField field = new JTextField(initial, 22);
        field.setFont(Theme.font(Font.BOLD, 17f));
        field.putClientProperty("JComponent.roundRect", true);
        field.setMargin(new Insets(4, 12, 4, 12));
        JPanel fieldRow = new JPanel(new BorderLayout(8, 0));
        fieldRow.setOpaque(false);
        fieldRow.add(field, BorderLayout.CENTER);
        if (suffix != null && !suffix.isEmpty()) fieldRow.add(Ui.label(suffix, Font.BOLD, 16f, Theme.MUTED), BorderLayout.EAST);
        fieldRow.setMaximumSize(new Dimension(420, 46));

        JLabel hint = Ui.label(rule, Font.PLAIN, 13f, Theme.MUTED);
        JButton suggestion = Ui.ghost("", Icons.Type.CHECK);
        suggestion.setForeground(Theme.ACCENT);
        suggestion.setVisible(false);
        suggestion.setFocusable(false);

        JPanel choiceRow = new JPanel(new GridLayout(1, Math.max(1, choices.size()), 10, 0));
        choiceRow.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        List<JToggleButton> toggles = new ArrayList<>();
        for (int i = 0; i < choices.size(); i++) {
            Choice c = choices.get(i);
            JToggleButton t = new JToggleButton("<html><b>" + c.label() + "</b>"
                    + (c.description().isEmpty() ? "" : "<br><span style='font-size:90%'>" + c.description() + "</span>")
                    + "</html>", c.icon() == null ? null : Icons.of(c.icon(), 22, Theme.TEXT));
            if (c.icon() != null) t.setSelectedIcon(Icons.of(c.icon(), 22, Theme.ON_ACCENT));
            t.setFont(Theme.font(Font.PLAIN, 14.5f));
            t.setHorizontalAlignment(SwingConstants.LEFT);
            t.setIconTextGap(12);
            t.setMargin(new Insets(10, 14, 10, 14));
            t.setFocusable(false);
            t.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            Ui.style(t, "arc: 16; borderWidth: 1; focusWidth: 0; innerFocusWidth: 0;"
                    + "background: " + Theme.hex(Theme.SURFACE_HI) + "; hoverBackground: #283748;"
                    + "borderColor: " + Theme.hex(Theme.BORDER) + ";"
                    + "selectedBackground: " + Theme.hex(Theme.ACCENT) + ";"
                    + "selectedForeground: " + Theme.hex(Theme.ON_ACCENT));
            t.setSelected(i == choice[0]);
            group.add(t);
            toggles.add(t);
            choiceRow.add(t);
        }
        choiceRow.setMaximumSize(new Dimension(460, 80));
        JLabel question = Ui.label(choiceQuestion == null ? " " : choiceQuestion, Font.BOLD, 14f, Theme.MUTED);

        for (JComponent c : new JComponent[] {heading, info, question, choiceRow, fieldRow, hint, suggestion}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        col.add(heading);
        col.add(Box.createVerticalStrut(6));
        col.add(info);
        if (!choices.isEmpty()) {
            col.add(Box.createVerticalStrut(16));
            col.add(question);
            col.add(Box.createVerticalStrut(8));
            col.add(choiceRow);
        }
        col.add(Box.createVerticalStrut(16));
        col.add(fieldRow);
        col.add(Box.createVerticalStrut(8));
        col.add(hint);
        col.add(Box.createVerticalStrut(4));
        col.add(suggestion);
        root.add(col, BorderLayout.CENTER);

        JButton cancel = Ui.secondary("Abbrechen", null);
        JButton ok = Ui.primary(okText, Icons.Type.CHECK);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        buttons.setOpaque(false);
        buttons.setBorder(BorderFactory.createEmptyBorder(18, 0, 0, 0));
        buttons.add(cancel);
        buttons.add(ok);
        root.add(buttons, BorderLayout.SOUTH);

        Runnable check = () -> {
            String name = field.getText().strip();
            String problem = validator.apply(choice[0], name);
            ok.setEnabled(problem == null);
            if (problem == null) {
                hint.setText(rule);
                hint.setForeground(Theme.MUTED);
                field.putClientProperty("JComponent.outline", null);
                suggestion.setVisible(false);
            } else {
                hint.setText(problem);
                hint.setForeground(name.isEmpty() ? Theme.MUTED : Theme.DANGER);
                field.putClientProperty("JComponent.outline", name.isEmpty() ? null : "error");
                String s = suggester == null || name.isEmpty() ? null : suggester.apply(name);
                boolean useful = s != null && !s.isEmpty() && validator.apply(choice[0], s) == null;
                suggestion.setText(useful ? "Vorschlag übernehmen: " + s : "");
                suggestion.putClientProperty("value", s);
                suggestion.setVisible(useful);
            }
            d.pack();
        };
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { check.run(); }
            @Override public void removeUpdate(DocumentEvent e) { check.run(); }
            @Override public void changedUpdate(DocumentEvent e) { check.run(); }
        });
        suggestion.addActionListener(e -> {
            field.setText((String) suggestion.getClientProperty("value"));
            field.requestFocusInWindow();
        });
        for (int i = 0; i < toggles.size(); i++) {
            int idx = i;
            toggles.get(i).addActionListener(e -> {
                if (choice[0] == idx) return;
                String before = initialName.apply(choice[0]);
                choice[0] = idx;
                if (field.getText().strip().equals(before)) {
                    field.setText(initialName.apply(idx)); // Vorschlag zur neuen Auswahl
                } else {
                    check.run();
                }
                field.requestFocusInWindow();
            });
        }
        Runnable submit = () -> {
            String name = field.getText().strip();
            if (validator.apply(choice[0], name) == null) {
                result[0] = new Result(choice[0], name);
                d.dispose();
            }
        };
        ok.addActionListener(e -> submit.run());
        field.addActionListener(e -> submit.run());
        cancel.addActionListener(e -> d.dispose());
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel");
        root.getActionMap().put("cancel", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { d.dispose(); }
        });
        cancel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        d.setContentPane(root);
        d.setResizable(false);
        check.run();
        d.pack();
        d.setLocationRelativeTo(owner);
        SwingUtilities.invokeLater(() -> {
            field.requestFocusInWindow();
            field.selectAll();
        });
        d.setVisible(true); // blockiert bis zum Schließen (modal)
        return result[0];
    }
}
