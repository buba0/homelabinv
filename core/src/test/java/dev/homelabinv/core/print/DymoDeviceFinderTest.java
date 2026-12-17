package dev.homelabinv.core.print;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.DymoDeviceFinder.HidInfo;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** FIXES B-01: device matching and the routing rule, without hardware or a database. */
class DymoDeviceFinderTest {
  static final HidInfo KEYBOARD =
      new HidInfo(0x05ac, 0x024f, "Magic Keyboard", "Apple", "kbd", 0x01, 0x06, 0);
  static final HidInfo MOUSE =
      new HidInfo(0x046d, 0xc52b, "USB Receiver", "Logitech", "mouse", 0x01, 0x02, 1);
  static final HidInfo DYMO_KBD_IF =
      new HidInfo(0x0922, 0x1005, "LabelManager 280", "DYMO", "dymo-if0", 0x01, 0x06, 0);
  static final HidInfo DYMO_PRINTER_IF =
      new HidInfo(0x0922, 0x1005, "LabelManager 280", "DYMO", "dymo-if1", 0xff00, 0x01, 1);

  @AfterEach
  void reset() {
    PrintService.localAgentName(null);
  }

  @Test
  void picksThePrinterInterfaceOfTheDymo() {
    List<HidInfo> devices = List.of(KEYBOARD, MOUSE, DYMO_KBD_IF, DYMO_PRINTER_IF);
    assertThat(DymoDeviceFinder.pick(devices, "hid:auto")).contains(DYMO_PRINTER_IF);
    assertThat(DymoDeviceFinder.pick(devices, "hid:0922:1005")).contains(DYMO_PRINTER_IF);
    assertThat(DymoDeviceFinder.pick(devices, "hid:0922:1002")).isEmpty();
    assertThat(DymoDeviceFinder.pick(devices, "hid:path:dymo-if0")).contains(DYMO_KBD_IF);
    assertThat(DYMO_PRINTER_IF.displayName()).isEqualTo("DYMO LabelManager 280");
  }

  @Test
  void anUnknownDymoProductIsStillTriedAfterKnownOnes() {
    HidInfo unknown = new HidInfo(0x0922, 0x9999, "New DYMO", "DYMO", "new", 0xff00, 0, 0);
    assertThat(DymoDeviceFinder.pick(List.of(unknown), "hid:auto")).contains(unknown);
    assertThat(DymoDeviceFinder.pick(List.of(unknown, DYMO_PRINTER_IF), "hid:auto"))
        .contains(DYMO_PRINTER_IF);
  }

  @Test
  void explainsWhatWasFound() {
    String m = DymoDeviceFinder.explain(List.of(KEYBOARD, MOUSE), "hid:auto", "studio.local");
    assertThat(m)
        .startsWith("No DYMO label maker found on this computer (studio.local).")
        .contains("Found 2 USB HID devices, none from DYMO (vendor 0922).")
        .contains("DYMO Connect is not running")
        .doesNotContain("Exception");
    assertThat(DymoDeviceFinder.explain(List.of(DYMO_PRINTER_IF), "hid:0922:1002", null))
        .contains("none matches \"hid:0922:1002\"");
    assertThatThrownBy(() -> DymoDeviceFinder.pick(List.of(), "usb:foo"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  static Printer printer(String connection, String agent) {
    return new Printer(
        null, "DYMO", "dymo_lm", connection, null, "d1_12", 180, agent, false, Map.of(), 0);
  }

  @Test
  void routingRule() {
    PrintService.localAgentName("studio");
    assertThat(PrintService.printsHere(printer("hid:auto", null))).isTrue();
    assertThat(PrintService.printsHere(printer("hid:auto", ""))).isTrue();
    assertThat(PrintService.printsHere(printer("hid:auto", "STUDIO"))).isTrue();
    assertThat(PrintService.printsHere(printer("hid:auto", "pi-labels"))).isFalse();
    assertThat(PrintService.printsHere(printer("tcp://10.0.0.5:9100", null))).isTrue();
  }
}
