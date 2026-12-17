package dev.homelabinv.core.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN 3.5: which templates print only the code. */
class LabelTemplateFitTest {
  @Test
  void codeAndQrOnlyFit() {
    assertThat(
            LabelTemplate.usesOnlyCode(
                "{\"elements\":[{\"type\":\"qr\",\"data\":\"{{ qr }}\"},"
                    + "{\"type\":\"text\",\"value\":\"{{ asset_tag }}\"}]}"))
        .isTrue();
    assertThat(LabelTemplate.usesOnlyCode("{\"elements\":[{\"value\":\"{{asset_tag}}\"}]}"))
        .isTrue();
  }

  @Test
  void anythingElseDoesNot() {
    assertThat(
            LabelTemplate.usesOnlyCode(
                "{\"elements\":[{\"value\":\"{{ asset_tag }}\"},{\"value\":\"{{ name }}\"}]}"))
        .isFalse();
    assertThat(
            LabelTemplate.usesOnlyCode(
                "{\"elements\":[{\"value\":\"S/N {{ serial_number }}\",\"if\":\"serial_number\"}]}"))
        .isFalse();
    assertThat(LabelTemplate.usesOnlyCode("{\"elements\":[{\"value\":\"{% if x %}\"}]}")).isFalse();
    assertThat(LabelTemplate.usesOnlyCode(null)).isFalse();
    assertThat(LabelTemplate.usesOnlyCode("{\"elements\":[]}"))
        .as("prints nothing known")
        .isFalse();
  }
}
