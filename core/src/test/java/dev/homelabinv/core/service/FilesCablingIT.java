package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Note;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.scan.ScanResult;
import dev.homelabinv.core.scan.ScanService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.core.util.Markdown;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 8: notes, attachments (20 MB PDF, photo), interfaces, connections, rack overlap (SPEC 9,
 * 2.5, 4.3).
 */
class FilesCablingIT {
  static TestDb t;
  static ItemService items;
  static Location rack;
  static Location room;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("files");
    items = new ItemService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        locs.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 12, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String cat, String name) {
    return items.create(
        t.editor,
        Map.of("category_id", cat, "name", name, "location_id", room.id()),
        Map.of(),
        List.of());
  }

  @Test
  void notesMarkdownMentionsAndDiff() {
    Item a = item("Server", "pve02");
    Item b = item("Hard drive (HDD)", "Disk");
    NoteService ns = new NoteService(t.db);
    Note n =
        ns.add(
            t.editor,
            a.id(),
            null,
            "issue",
            "Fan 3 noisy, see #"
                + b.assetTag()
                + "\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n- [x] done\n\n<script>x</script>",
            true);
    String html = Markdown.toHtml(n.body());
    assertThat(html)
        .contains("href=\"inv://item/" + b.assetTag() + "\"")
        .contains("<table>")
        .contains("checkbox")
        .doesNotContain("<script>");
    assertThat(ns.mentioning(b.assetTag())).extracting(Note::id).containsExactly(n.id());
    Note e = ns.update(t.editor, n.id(), n.version(), "fix", "Fan 3 replaced", false);
    assertThat(e.kind()).isEqualTo("fix");
    assertThat(ns.previousBody(n.id())).startsWith("Fan 3 noisy");
    assertThatThrownBy(() -> ns.add(t.editor, a.id(), null, "note", "  ", false))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> ns.add(t.viewer, a.id(), null, "note", "x", false))
        .isInstanceOf(dev.homelabinv.core.error.PermissionDeniedException.class);
    assertThat(t.count("SELECT COUNT(*) FROM notes WHERE MATCH(body) AGAINST ('replaced')"))
        .isEqualTo(1);
  }

  static byte[] bigPdf(int mb) throws Exception {
    try (PDDocument doc = new PDDocument()) {
      PDPage page = new PDPage();
      doc.addPage(page);
      try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
        cs.beginText();
        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 18);
        cs.newLineAtOffset(72, 700);
        cs.showText("Dell R730 owner's manual");
        cs.endText();
      }
      byte[] junk = new byte[mb * 1024 * 1024];
      new Random(1).nextBytes(junk);
      PDEmbeddedFile ef = new PDEmbeddedFile(doc, new java.io.ByteArrayInputStream(junk));
      PDComplexFileSpecification fs = new PDComplexFileSpecification();
      fs.setFile("blob.bin");
      fs.setEmbeddedFile(ef);
      PDEmbeddedFilesNameTreeNode tree = new PDEmbeddedFilesNameTreeNode();
      tree.setNames(Map.of("blob.bin", fs));
      PDDocumentNameDictionary names = new PDDocumentNameDictionary(doc.getDocumentCatalog());
      names.setEmbeddedFiles(tree);
      doc.getDocumentCatalog().setNames(names);
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      doc.save(bo);
      return bo.toByteArray();
    }
  }

  /** A JPEG with an Exif APP1 segment that carries "GPS" data. */
  static byte[] photoWithGps() throws Exception {
    BufferedImage img = new BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB);
    var g = img.createGraphics();
    g.setColor(java.awt.Color.ORANGE);
    g.fillRect(0, 0, 1600, 1200);
    g.dispose();
    ByteArrayOutputStream bo = new ByteArrayOutputStream();
    ImageIO.write(img, "jpg", bo);
    byte[] j = bo.toByteArray();
    byte[] payload =
        ("Exif\0\0GPSLatitude 52.2297 GPSLongitude 21.0122").getBytes(StandardCharsets.ISO_8859_1);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(j, 0, 2); // SOI
    out.write(0xFF);
    out.write(0xE1);
    int len = payload.length + 2;
    out.write(len >> 8);
    out.write(len & 0xFF);
    out.write(payload);
    out.write(j, 2, j.length - 2);
    return out.toByteArray();
  }

  @Test
  void attachmentsPdfPhotoDedupeThumbsAndPurge() throws Exception {
    Item a = item("Server", "R730 files");
    AttachmentService as = new AttachmentService(t.db);
    byte[] pdf = bigPdf(20);
    assertThat(pdf.length).isGreaterThan(20 * 1024 * 1024);
    AttachmentService.Attachment manual =
        as.add(t.editor, "item", a.id(), "r730-manual.pdf", pdf, null, null);
    assertThat(manual.kind()).isEqualTo("manual");
    assertThat(as.data(manual.id())).isEqualTo(pdf);
    assertThat(as.thumb(manual.id(), 256)).isNotNull(); // first page rendered

    byte[] photo = photoWithGps();
    assertThat(new String(photo, StandardCharsets.ISO_8859_1)).contains("GPSLatitude");
    AttachmentService.Attachment ph =
        as.add(t.editor, "item", a.id(), "front.jpg", photo, null, null);
    assertThat(ph.kind()).isEqualTo("photo");
    byte[] stored = as.data(ph.id());
    assertThat(new String(stored, StandardCharsets.ISO_8859_1))
        .doesNotContain("GPSLatitude")
        .doesNotContain("Exif");
    BufferedImage t256 = ImageIO.read(new java.io.ByteArrayInputStream(as.thumb(ph.id(), 256)));
    BufferedImage t1024 = ImageIO.read(new java.io.ByteArrayInputStream(as.thumb(ph.id(), 1024)));
    assertThat(Math.max(t256.getWidth(), t256.getHeight())).isEqualTo(256);
    assertThat(Math.max(t1024.getWidth(), t1024.getHeight())).isEqualTo(1024);
    // same bytes again → one blob
    as.add(t.editor, "item", a.id(), "manual-copy.pdf", pdf, "manual", null);
    assertThat(t.count("SELECT COUNT(*) FROM attachment_blobs WHERE size_bytes = " + pdf.length))
        .isEqualTo(1);
    as.setMainPhoto(t.editor, a.id(), ph.id());
    assertThat(items.get(a.id()).photoId()).isEqualTo(ph.id());
    assertThatThrownBy(
            () -> as.add(t.editor, "item", a.id(), "IMG_0001.HEIC", new byte[10], null, null))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("HEIC");
    assertThatThrownBy(() -> as.add(t.editor, "item", a.id(), "x.exe", new byte[10], null, null))
        .isInstanceOf(ValidationException.class);
    assertThat(as.list("item", a.id())).hasSize(3);
    // delete the photo → purge removes its blob; the PDF blob stays (still referenced)
    as.delete(t.editor, ph.id());
    assertThat(items.get(a.id()).photoId()).isNull();
    assertThat(AttachmentService.purgeOrphanBlobs(t.db))
        .isZero(); // a soft-deleted row still points at it
    t.sql("DELETE FROM attachments WHERE deleted_at IS NOT NULL");
    assertThat(AttachmentService.purgeOrphanBlobs(t.db)).isEqualTo(1);
    assertThat(t.count("SELECT COUNT(*) FROM attachment_blobs WHERE size_bytes = " + pdf.length))
        .isEqualTo(1);
  }

  @Test
  void interfacesConnectionsAndCableQr() {
    Item sw =
        items.create(
            t.editor,
            Map.of("category_id", "Network switch", "name", "SW1", "location_id", room.id()),
            Map.of(),
            List.of());
    Item hv =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Server",
                "name",
                "Dell R730",
                "location_id",
                room.id(),
                "hostname",
                "pve02"),
            Map.of(),
            List.of());
    NetworkService net = new NetworkService(t.db);
    var gi12 =
        net.save(
            t.editor,
            new NetworkService.Iface(
                null, sw.id(), "Gi12", "ethernet", 1000, null, null, "10 untagged", true, 0));
    var eth0 =
        net.save(
            t.editor,
            new NetworkService.Iface(
                null,
                hv.id(),
                "eth0",
                "ethernet",
                10000,
                "AA-BB-CC-00-11-22",
                "192.168.1.12",
                null,
                false,
                0));
    assertThat(eth0.mac()).isEqualTo("aa:bb:cc:00:11:22");
    assertThatThrownBy(
            () ->
                net.save(
                    t.editor,
                    new NetworkService.Iface(
                        null, hv.id(), "eth0", "ethernet", null, null, null, null, false, 0)))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                net.save(
                    t.editor,
                    new NetworkService.Iface(
                        null,
                        sw.id(),
                        "Gi13",
                        "ethernet",
                        null,
                        "aabb.cc00.1122",
                        null,
                        null,
                        false,
                        0)))
        .isInstanceOf(ConflictException.class);
    Item cable =
        items.create(
            t.editor,
            Map.of("category_id", "Network cable", "name", "Cat6 1m", "location_id", room.id()),
            Map.of(),
            List.of());
    NetworkService.Connection c =
        net.connect(t.editor, gi12.id(), eth0.id(), cable.id(), null, null);
    assertThat(c.labelText()).isEqualTo("SW1:Gi12 ↔ PVE02:eth0");
    assertThat(c.cableTag()).isEqualTo(cable.assetTag());
    var gi13 =
        net.save(
            t.editor,
            new NetworkService.Iface(
                null, sw.id(), "Gi13", "ethernet", null, null, null, null, false, 0));
    assertThatThrownBy(() -> net.connect(t.editor, gi13.id(), eth0.id(), null, null, null))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(() -> net.connect(t.editor, gi13.id(), gi13.id(), null, null, null))
        .isInstanceOf(ValidationException.class);
    // the cable label's QR resolves back to the connection
    ScanResult r = new ScanService(t.db).resolve(c.qr());
    assertThat(r).isInstanceOf(ScanResult.ConnectionHit.class);
    assertThat(net.connections(hv.id())).hasSize(1);
    // MAC scan finds the item
    assertThat(new ScanService(t.db).resolve("aabbcc001122"))
        .isInstanceOf(ScanResult.ItemHit.class);
    net.disconnect(t.editor, c.id());
    assertThat(net.connections(hv.id())).isEmpty();
    assertThat(net.connect(t.editor, gi13.id(), eth0.id(), null, "uplink", null).labelText())
        .isEqualTo("uplink");
    net.deleteInterface(t.editor, gi12.id());
    net.save(
        t.editor,
        new NetworkService.Iface(
            null, sw.id(), "Gi12", "sfp", null, null, null, null, false, 0)); // name free again
  }

  @Test
  void rackDragRefusesOverlaps() {
    Item a =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Server",
                "name",
                "R1",
                "location_id",
                rack.id(),
                "rack_u_start",
                1,
                "rack_u_height",
                2),
            Map.of(),
            List.of());
    Item b =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Server",
                "name",
                "R2",
                "location_id",
                rack.id(),
                "rack_u_start",
                5,
                "rack_u_height",
                2),
            Map.of(),
            List.of());
    List<Item> occ = items.rackOccupants(rack.id());
    // the rack view's ghost uses the same rule as the service
    assertThat(ItemService.rackFree(12, occ, b.id(), new ItemService.RackPos(2, 2, RackFace.FRONT)))
        .isFalse();
    assertThat(ItemService.rackFree(12, occ, b.id(), new ItemService.RackPos(3, 2, RackFace.FRONT)))
        .isTrue();
    assertThat(
            ItemService.rackFree(12, occ, b.id(), new ItemService.RackPos(11, 2, RackFace.FRONT)))
        .isTrue();
    assertThat(
            ItemService.rackFree(12, occ, b.id(), new ItemService.RackPos(12, 2, RackFace.FRONT)))
        .isFalse(); // past the top
    assertThatThrownBy(
            () ->
                items.setRackPosition(
                    t.editor, b.id(), new ItemService.RackPos(2, 2, RackFace.FRONT)))
        .isInstanceOf(ConflictException.class);
    assertThat(
            items
                .setRackPosition(t.editor, b.id(), new ItemService.RackPos(3, 2, RackFace.FRONT))
                .rackUStart())
        .isEqualTo(3);
    assertThat(items.get(a.id()).rackUStart()).isEqualTo(1);
  }
}
