package dev.homelabinv.core.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** FILTERS.md 9.2 unit tests: the 6.1 grammar, round trips, errors and "Reads:". */
class TextFilterTest {
  static final UUID RACK_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  static final UUID RACK_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
  static final UUID NETWORK = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
  static final UUID SERVERS = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
  static final UUID ITEM = UUID.fromString("00000000-0000-0000-0000-000000000400");

  /** Names ↔ ids without a database. */
  static final Resolver FAKE =
      new Resolver() {
        final Map<String, UUID> ids =
            Map.of(
                "rack a",
                RACK_A,
                "lab-rack-a",
                RACK_A,
                "rack b",
                RACK_B,
                "lab-rack-b",
                RACK_B,
                "network",
                NETWORK,
                "servers",
                SERVERS,
                "inv-000400",
                ITEM);
        final Map<UUID, String> names =
            Map.of(
                RACK_A,
                "LAB-RACK-A",
                RACK_B,
                "LAB-RACK-B",
                NETWORK,
                "Network",
                SERVERS,
                "Servers",
                ITEM,
                "INV-000400");

        @Override
        public Optional<UUID> id(Field.Ref ref, String typed) {
          return Optional.ofNullable(ids.get(typed.toLowerCase(java.util.Locale.ROOT)));
        }

        @Override
        public Optional<String> name(Field.Ref ref, UUID id) {
          return Optional.ofNullable(names.get(id));
        }

        @Override
        public List<Choice> choices(Field f) {
          if (f.key().equals("condition")) {
            return List.of(new Choice("good", "Good"), new Choice("broken", "Broken"));
          }
          return Resolver.NONE.choices(f);
        }
      };

  static final TextFilter TF = new TextFilter(ItemFields.builtInRegistry(), FAKE, 6);

  static List<FilterNode> items(String text) {
    TextFilter.Parsed p = TF.parse(text);
    assertThat(p.problems()).as(text).isEmpty();
    return p.spec().root().items();
  }

  static Cond one(String text) {
    List<FilterNode> n = items(text);
    assertThat(n).hasSize(1);
    return (Cond) n.get(0);
  }

  @Test
  void plainWordsAndPhrases() {
    Cond c = one("switch cisco \"rack a\"");
    assertThat(c.field()).isEqualTo("words");
    assertThat(c.value()).isEqualTo(List.of("switch", "cisco", "rack a"));
  }

  @Test
  void choicesByKeyLabelOrSlug() {
    assertThat(one("status:in-use").value()).isEqualTo(List.of("deployed"));
    assertThat(one("status:in-use,in-stock").value()).isEqualTo(List.of("deployed", "in_stock"));
    assertThat(one("status:\"In use\"").value()).isEqualTo(List.of("deployed"));
    Cond neg = one("-status:retired");
    assertThat(neg.not()).isTrue();
    assertThat(one("NOT status:retired").not()).isTrue();
    assertThat(one("cond:broken").value()).isEqualTo(List.of("broken"));
  }

  @Test
  void numbersAndRanges() {
    Cond c = one("price>500");
    assertThat(c.cmp()).isEqualTo(Cmp.GT);
    assertThat(c.value()).isEqualTo("500");
    assertThat(one("price>=500").cmp()).isEqualTo(Cmp.GE);
    assertThat(one("price:>500").cmp()).isEqualTo(Cmp.GT);
    Cond r = one("u:10..20");
    assertThat(r.cmp()).isEqualTo(Cmp.BETWEEN);
    assertThat(r.value()).isEqualTo(List.of("10", "20"));
  }

  @Test
  void customFieldsNeedTheRegistry() {
    TextFilter tf =
        new TextFilter(
            new FieldRegistry(
                "items",
                List.of(
                    ItemFields.builtIn().get(0),
                    ItemFields.customField("ram", "RAM (GB)", "int"),
                    ItemFields.customField("os_version", "OS version", "text"))),
            FAKE,
            6);
    TextFilter.Parsed p = tf.parse("cf.ram:>=32 cf.os_version:14*");
    assertThat(p.problems()).isEmpty();
    Cond ram = (Cond) p.spec().root().items().get(0);
    assertThat(ram.cmp()).isEqualTo(Cmp.GE);
    Cond os = (Cond) p.spec().root().items().get(1);
    assertThat(os.cmp()).isEqualTo(Cmp.PATTERN);
  }

  @Test
  void datesMonthsYearsRangesAndRelative() {
    assertThat(one("bought:2025").cmp()).isEqualTo(Cmp.IS);
    assertThat(one("bought:2025-03").value()).isEqualTo("2025-03");
    assertThat(one("bought:2025-01-01..2025-06-30").cmp()).isEqualTo(Cmp.BETWEEN);
    Cond next = one("warranty:next90d");
    assertThat(next.cmp()).isEqualTo(Cmp.NEXT);
    assertThat(next.value()).isEqualTo(Map.of("n", 90, "unit", "d"));
    assertThat(one("added:last7d").cmp()).isEqualTo(Cmp.LAST);
    assertThat(one("seen:>180d").cmp()).isEqualTo(Cmp.AGO);
    // the old syntax: warranty:<90d means "ends within the next 90 days" (future field)
    assertThat(one("warranty:<90d").cmp()).isEqualTo(Cmp.NEXT);
    assertThat(one("warranty:>1y").cmp()).isEqualTo(Cmp.AHEAD);
    assertThat(one("warranty:expired").cmp()).isEqualTo(Cmp.BEFORE);
    assertThat(one("warranty:none").cmp()).isEqualTo(Cmp.EMPTY);
    assertThat(one("bought:this_year").cmp()).isEqualTo(Cmp.THIS);
  }

  @Test
  void existsAndReferences() {
    assertThat(one("has:label").field()).isEqualTo("has_label");
    assertThat(one("no:location").cmp()).isEqualTo(Cmp.HAS_NOT);
    assertThat(items("has:notes has:links")).hasSize(2);
    Cond loc = one("loc:\"Rack A\"");
    assertThat(loc.value()).isEqualTo(RACK_A.toString());
    assertThat(loc.opt("inside")).isTrue();
    Cond exact = one("loc=LAB-RACK-A");
    assertThat(exact.opt("inside")).isFalse();
    assertThat(one("cat:network").value()).isEqualTo(NETWORK.toString());
    assertThat(one("linked:INV-000400").value()).isEqualTo(ITEM.toString());
    assertThat(one("link:dongle").field()).isEqualTo("link_type");
    assertThat(one("model:SG3*").cmp()).isEqualTo(Cmp.PATTERN);
    assertThat(one("code:inv-400").value()).isEqualTo("INV-000400");
  }

  @Test
  void orBindsLooserThanAndAndGroups() {
    List<FilterNode> n = items("a b OR c");
    assertThat(n).hasSize(1);
    Group or = (Group) n.get(0);
    assertThat(or.op()).isEqualTo(FilterNode.Op.OR);
    assertThat(or.items().get(0)).isInstanceOf(Group.class);
    List<FilterNode> g =
        items(
            "cat:network,servers warranty:next90d (loc:\"Rack A\" OR loc:\"Rack B\") -status:retired");
    assertThat(g).hasSize(4);
    assertThat(((Group) g.get(2)).op()).isEqualTo(FilterNode.Op.OR);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "switch cisco",
        "status:in-use,in-stock -status:retired",
        "price>500 u:10..20 bought:2025-03 bought:2025-01-01..2025-06-30",
        "warranty:next90d added:last7d seen:>180d warranty:expired",
        "has:label no:location has:notes",
        "loc:\"Rack A\" loc=LAB-RACK-B cat:network",
        "cat:network,servers warranty:next90d (loc:\"Rack A\" OR loc:\"Rack B\") -status:retired",
        "linked:INV-000400 link:dongle model:SG3*",
        "NOT (status:sold OR status:lost) name=\"Core switch\""
      })
  void roundTripTextSpecText(String text) {
    FilterSpec a = TF.parseStrict(text);
    String printed = TF.print(a);
    FilterSpec b = TF.parseStrict(printed);
    assertThat(b.root()).as(printed).isEqualTo(a.root());
    assertThat(FilterSpec.parse(a.json()).root()).as("JSON round trip").isEqualTo(a.root());
  }

  @Test
  void errorsHavePositionsAndTheRestStillFilters() {
    TextFilter.Parsed p = TF.parse("status:in-use warrenty:next90d cisco");
    assertThat(p.problems()).hasSize(1);
    TextFilter.Problem pr = p.problems().get(0);
    assertThat(pr.position()).isEqualTo(14);
    assertThat(pr.message()).contains("No field 'warrenty'").contains("Did you mean warranty?");
    assertThat(p.spec().root().items()).hasSize(2);
    assertThat(TF.parse("price>abc").problems().get(0).message()).contains("isn't a number");
    assertThat(TF.parse("(status:sold").problems().get(0).message()).contains("Missing )");
    assertThatThrownBy(() -> TF.parseStrict("status:nonsense")).isInstanceOf(FilterException.class);
  }

  @Test
  void readsSentence() {
    FilterSpec s =
        TF.parseStrict(
            "cat:network,servers warranty:next90d (loc:\"Rack A\" OR loc:\"Rack B\") -status:retired");
    assertThat(TF.reads(s))
        .isEqualTo(
            "Category is Network or Servers (including inside), and warranty end is in the next 90"
                + " days, and (location is LAB-RACK-A (including inside), or location is LAB-RACK-B"
                + " (including inside)), and not (status is Retired).");
    assertThat(TF.reads(FilterSpec.empty("items"))).isEqualTo("Everything.");
  }

  @Test
  void limitsAreEnforcedByTheCompiler() {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < 51; i++) {
      b.append("price>").append(i).append(' ');
    }
    FilterSpec many = TF.parseStrict(b.toString());
    assertThatThrownBy(
            () ->
                new FilterCompiler(ItemFields.builtInRegistry(), java.time.ZoneOffset.UTC)
                    .compile(many.root()))
        .hasMessageContaining("at most 50");
    FilterSpec deep = TF.parseStrict("((((( status:sold )))))");
    assertThat(FilterNode.depth(deep.root())).isLessThanOrEqualTo(2);
  }

  @Test
  void relativeDatesResolveAcrossMonthEndsAndLeapYears() {
    assertThat(DateValue.minus(java.time.LocalDate.of(2024, 3, 31), new DateValue.Rel(1, 'm')))
        .isEqualTo(java.time.LocalDate.of(2024, 2, 29));
    assertThat(DateValue.plus(java.time.LocalDate.of(2024, 2, 29), new DateValue.Rel(1, 'y')))
        .isEqualTo(java.time.LocalDate.of(2025, 2, 28));
    assertThat(DateValue.range("2024-02")[1]).isEqualTo(java.time.LocalDate.of(2024, 3, 1));
  }
}
