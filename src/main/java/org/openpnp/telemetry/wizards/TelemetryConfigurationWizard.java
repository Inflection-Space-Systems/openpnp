package org.openpnp.telemetry.wizards;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.border.TitledBorder;

import org.openpnp.Translations;
import org.openpnp.gui.support.AbstractConfigurationWizard;
import org.openpnp.gui.support.IntegerConverter;
import org.openpnp.gui.support.MessageBoxes;
import org.openpnp.telemetry.TelemetryService;

import com.jgoodies.forms.layout.ColumnSpec;
import com.jgoodies.forms.layout.FormLayout;
import com.jgoodies.forms.layout.FormSpecs;
import com.jgoodies.forms.layout.RowSpec;

@SuppressWarnings("serial")
public class TelemetryConfigurationWizard extends AbstractConfigurationWizard {
    private final TelemetryService telemetry;
    private final JCheckBox logEnabled;
    private final JCheckBox apiEnabled;
    private final JTextField apiPort;

    public TelemetryConfigurationWizard(TelemetryService telemetry) {
        this.telemetry = telemetry;

        JPanel panel = new JPanel();
        panel.setBorder(new TitledBorder(null,
                Translations.getString("TelemetryConfigurationWizard.Panel.Border.title"), //$NON-NLS-1$
                TitledBorder.LEADING, TitledBorder.TOP, null, null));
        contentPanel.add(panel);
        panel.setLayout(new FormLayout(
                new ColumnSpec[] {FormSpecs.RELATED_GAP_COLSPEC, FormSpecs.DEFAULT_COLSPEC,
                        FormSpecs.RELATED_GAP_COLSPEC, FormSpecs.DEFAULT_COLSPEC,},
                new RowSpec[] {FormSpecs.RELATED_GAP_ROWSPEC, FormSpecs.DEFAULT_ROWSPEC,
                        FormSpecs.RELATED_GAP_ROWSPEC, FormSpecs.DEFAULT_ROWSPEC,
                        FormSpecs.RELATED_GAP_ROWSPEC, FormSpecs.DEFAULT_ROWSPEC,}));

        JLabel lblLogEnabled = new JLabel(
                Translations.getString("TelemetryConfigurationWizard.LogEnabledLabel.text")); //$NON-NLS-1$
        lblLogEnabled.setToolTipText(
                Translations.getString("TelemetryConfigurationWizard.LogEnabledLabel.toolTipText")); //$NON-NLS-1$
        panel.add(lblLogEnabled, "2, 2, right, default");
        logEnabled = new JCheckBox();
        panel.add(logEnabled, "4, 2");

        JLabel lblApiEnabled = new JLabel(
                Translations.getString("TelemetryConfigurationWizard.ApiEnabledLabel.text")); //$NON-NLS-1$
        lblApiEnabled.setToolTipText(
                Translations.getString("TelemetryConfigurationWizard.ApiEnabledLabel.toolTipText")); //$NON-NLS-1$
        panel.add(lblApiEnabled, "2, 4, right, default");
        apiEnabled = new JCheckBox();
        panel.add(apiEnabled, "4, 4");

        JLabel lblApiPort = new JLabel(
                Translations.getString("TelemetryConfigurationWizard.ApiPortLabel.text")); //$NON-NLS-1$
        lblApiPort.setToolTipText(
                Translations.getString("TelemetryConfigurationWizard.ApiPortLabel.toolTipText")); //$NON-NLS-1$
        panel.add(lblApiPort, "2, 6, right, default");
        apiPort = new JTextField();
        apiPort.setColumns(8);
        panel.add(apiPort, "4, 6");
    }

    @Override
    public void createBindings() {
        addWrappedBinding(telemetry, "logEnabled", logEnabled, "selected");
        addWrappedBinding(telemetry, "apiEnabled", apiEnabled, "selected");
        addWrappedBinding(telemetry, "apiPort", apiPort, "text", new IntegerConverter());
    }

    @Override
    public void validateInput() throws Exception {
        int port;
        try {
            port = Integer.parseInt(apiPort.getText().trim());
        }
        catch (NumberFormatException e) {
            throw new Exception("The API port must be a whole number.");
        }
        if (port < 1 || port > 65535) {
            throw new Exception("The API port must be between 1 and 65535.");
        }
    }

    @Override
    protected void saveToModel() {
        super.saveToModel();
        try {
            telemetry.restart();
        }
        catch (Exception e) {
            MessageBoxes.errorBox(getTopLevelAncestor(), "Telemetry", e);
        }
    }
}
