package dev.homelabinv.desktop.ui;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.service.SettingDefs;
import java.util.List;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import org.junit.jupiter.api.Test;

/** Every field gets a tooltip with what it is for and example values. */
class FieldHelpTest {

  @Test
  void aFieldGetsTheHelpOfTheLabelBeforeIt() {
    JPanel p = new JPanel();
    JTextField name = new JTextField();
    JTextField host = new JTextField();
    p.add(new JLabel("Name •"));
    p.add(name);
    p.add(new JLabel("Hostname"));
    p.add(host);
    FieldHelp.apply(p);
    assertThat(host.getToolTipText()).contains("<b>Hostname</b>").contains("pve02");
    assertThat(name.getToolTipText()).contains("<b>Name</b>").contains("Dell R730");
  }

  @Test
  void aFieldInsideAPanelUsesTheLabelBeforeThePanel() {
    JPanel p = new JPanel();
    JPanel picker = new JPanel();
    JTextField loc = new JTextField();
    picker.add(loc);
    p.add(new JLabel("Location •"));
    p.add(picker);
    FieldHelp.apply(p);
    assertThat(loc.getToolTipText()).contains("HOME-LAB-RACKA");
  }

  @Test
  void existingTooltipsAndUnknownLabelsAreLeftAlone() {
    JPanel p = new JPanel();
    JTextField a = new JTextField();
    a.setToolTipText("mine");
    JTextField b = new JTextField();
    p.add(new JLabel("Hostname"));
    p.add(a);
    p.add(new JLabel("Something nobody described"));
    p.add(b);
    FieldHelp.apply(p);
    assertThat(a.getToolTipText()).isEqualTo("mine");
    assertThat(b.getToolTipText()).isNull();
  }

  @Test
  void checkBoxesUseTheirOwnTextAndSpinnersInheritTheirSetting() {
    JPanel p = new JPanel();
    JCheckBox pinned = new JCheckBox("Pinned");
    p.add(pinned);
    JPanel control = new JPanel();
    control.setToolTipText(FieldHelp.tip("Default loan length", "Due date suggested", "14"));
    JSpinner s = new JSpinner();
    control.add(s);
    p.add(control);
    FieldHelp.apply(p);
    assertThat(pinned.getToolTipText()).contains("top of the item's notes");
    assertThat(s.getToolTipText()).contains("Default loan length");
  }

  @Test
  void everySettingHasAHelpLineAndMostHaveExamples() {
    for (SettingDefs.Def d : SettingDefs.all()) {
      String tip = FieldHelp.setting(d);
      assertThat(tip).as(d.key()).contains("<b>").contains(FieldHelp.esc(d.help()));
      switch (d.type()) {
        case INT, DECIMAL, CHOICE, TIME, TIME_RANGE, INT_LIST, TIMEZONE, CURRENCY ->
            assertThat(tip).as(d.key()).contains("Examples:");
        default -> {}
      }
    }
  }

  @Test
  void customFieldsGetExamplesForTheirType() {
    assertThat(FieldHelp.custom("RAM", "Installed memory", FieldType.INT, "GB", List.of()))
        .contains("RAM (GB)")
        .contains("Installed memory")
        .contains("16");
    assertThat(FieldHelp.custom("Form factor", null, FieldType.SELECT, null, List.of("1U", "2U")))
        .contains("1U, 2U");
    assertThat(FieldHelp.custom("Bought", null, FieldType.DATE, null, List.of()))
        .contains("YYYY-MM-DD");
  }

  @Test
  void statusFieldsCombineTheirHintWithExamples() {
    assertThat(FieldHelp.status("Hostname", "optional", "TEXT"))
        .contains("optional")
        .contains("pve02");
    assertThat(FieldHelp.status("Sold price", null, "DECIMAL")).contains("buyer paid");
  }
}
