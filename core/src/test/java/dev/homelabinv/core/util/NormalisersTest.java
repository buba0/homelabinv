package dev.homelabinv.core.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.LocationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** SPEC 16.3 unit tests: tag normaliser, MAC normaliser, bytes parser, short-code suggester. */
class NormalisersTest {
  @ParameterizedTest
  @CsvSource({
    "HL-123, HL-000123",
    "' hl-000123 ', HL-000123",
    "CBL-42, CBL-000042",
    "HL-1234567, HL-1234567"
  })
  void assetTags(String in, String out) {
    assertThat(AssetTags.normalise(in, 6)).contains(out);
  }

  @Test
  void notTags() {
    assertThat(AssetTags.normalise("HOME-LAB", 6)).isEmpty();
    assertThat(AssetTags.normalise("WX12345", 6)).isEmpty(); // a serial, not a tag
    assertThat(AssetTags.normalise("hl123", 6)).isEmpty();
    assertThat(AssetTags.normalise("", 6)).isEmpty();
    assertThat(AssetTags.normalise("TOOLONG-1", 6)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "AA:BB:CC:DD:EE:FF, aa:bb:cc:dd:ee:ff",
    "aa-bb-cc-dd-ee-ff, aa:bb:cc:dd:ee:ff",
    "aabb.ccdd.eeff, aa:bb:cc:dd:ee:ff",
    "AABBCCDDEEFF, aa:bb:cc:dd:ee:ff",
    "' 00:1a:2b:3c:4d:5e ', 00:1a:2b:3c:4d:5e"
  })
  void macs(String in, String out) {
    assertThat(Macs.normalise(in)).contains(out);
  }

  @Test
  void notMacs() {
    assertThat(Macs.normalise("aa:bb:cc:dd:ee")).isEmpty();
    assertThat(Macs.normalise("gg:bb:cc:dd:ee:ff")).isEmpty();
    assertThat(Macs.normalise("aab:bcc:dde:eff")).isEmpty();
    assertThat(Macs.normalise("HL-000123")).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "8TB, 8000000000000",
    "960 GB, 960000000000",
    "512GiB, 549755813888",
    "4000000000, 4000000000",
    "1.5 TB, 1500000000000",
    "2tib, 2199023255552",
    "500B, 500",
    "'1,2 TB', 1200000000000"
  })
  void bytes(String in, long out) {
    assertThat(Bytes.parse(in)).isEqualTo(out);
  }

  @Test
  void badBytes() {
    assertThatThrownBy(() -> Bytes.parse("lots")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Bytes.parse("8 TBB")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Bytes.parse("8iB")).isInstanceOf(IllegalArgumentException.class);
    assertThat(Bytes.format(8_000_000_000_000L)).isEqualTo("8 TB");
    assertThat(Bytes.format(960_197_124_096L)).isEqualTo("960.2 GB");
    assertThat(Bytes.format(8_001_563_222_016L)).isEqualTo("8 TB"); // SPEC 6.4 example
  }

  @ParameterizedTest
  @CsvSource({
    "Rack A, RACKA",
    "Bin 4, BIN04",
    "Basement, BSMT",
    "Home, HOME",
    "Shelf 2, SHLF02",
    "Biuro Łódź, BRLODZ",
    "x, X1"
  })
  void shortCodes(String in, String out) {
    assertThat(ShortCodes.suggest(in)).isEqualTo(out);
    assertThat(ShortCodes.valid(out)).isTrue();
  }

  @Test
  void ipLiteralsOnly() {
    assertThat(IpAddresses.valid("192.168.1.12")).isTrue();
    assertThat(IpAddresses.valid("fe80::1")).isTrue();
    assertThat(IpAddresses.valid("192.168.1.256")).isFalse();
    assertThat(IpAddresses.valid("hv02")).isFalse(); // never resolved through DNS
    assertThat(IpAddresses.valid("example.com")).isFalse();
  }

  @Test
  void locationParentTable() {
    assertThat(LocationType.SITE.allowsParent(null)).isTrue();
    assertThat(LocationType.ROOM.allowsParent(null)).isFalse();
    assertThat(LocationType.OTHER.allowsParent(null)).isFalse();
    assertThat(LocationType.RACK.allowsParent(LocationType.ROOM)).isTrue();
    assertThat(LocationType.RACK.allowsParent(LocationType.SHELF)).isFalse();
    assertThat(LocationType.CONTAINER.allowsParent(LocationType.CONTAINER)).isTrue();
    assertThat(LocationType.VEHICLE.allowsParent(LocationType.BUILDING)).isFalse();
    assertThat(LocationType.OTHER.allowsParent(LocationType.DRAWER)).isTrue();
  }
}
