package app.mapero.wifi.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.mapero.wifi.data.WifiApSummary;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Exportación a CSV y KML. Pruebas de JVM, sin emulador.
 */
public class ExporterTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static WifiApSummary ap(String bssid, String ssid, Boolean open) {
        WifiApSummary x = new WifiApSummary();
        x.bssid = bssid;
        x.ssid = ssid;
        x.avgRssi = -61.25;
        x.avgLatitude = -27.367;
        x.avgLongitude = -55.8965;
        x.samples = 12;
        x.open = open;
        x.band = 1;
        return x;
    }

    private static String leer(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void csvTieneUnaFilaPorRedConTodasLasColumnas() throws Exception {
        List<WifiApSummary> aps = Arrays.asList(
                ap("02:00:00:00:00:01", "Casa Gomez", false),
                ap("02:00:00:00:00:02", "", true));
        File f = Exporter.toCsv(tmp.getRoot(), aps);

        assertEquals("mapero.csv", f.getName());
        String[] lineas = leer(f).split("\n");
        assertEquals(3, lineas.length);
        int columnas = lineas[0].split(",", -1).length;
        for (String linea : lineas) {
            assertEquals(linea, columnas, linea.split(",", -1).length);
        }
        assertTrue(lineas[1].endsWith(",-61.3,,12") || lineas[1].endsWith(",-61.2,,12"));
    }

    @Test
    public void kmlEscapaLosNombres() throws Exception {
        File f = Exporter.toKml(tmp.getRoot(),
                Arrays.asList(ap("02:00:00:00:00:03", "Bar <Tito> & Cia", false)));

        String kml = leer(f);
        assertTrue(kml.contains("<name>Bar &lt;Tito&gt; &amp; Cia</name>"));
        assertTrue(kml.contains("<Document><name>Mapero</name>"));
    }

    @Test
    public void filtroDeSeguridadNoRompeConRedesSinDato() {
        Exporter.Filters abiertas = new Exporter.Filters();
        abiertas.filterType = 1;
        Exporter.Filters protegidas = new Exporter.Filters();
        protegidas.filterType = 2;
        Exporter.Filters sinDato = new Exporter.Filters();
        sinDato.filterType = 3;

        WifiApSummary desconocida = ap("02:00:00:00:00:04", "Depto 4A", null);
        assertFalse(abiertas.matches(desconocida));
        assertFalse(protegidas.matches(desconocida));
        assertTrue(sinDato.matches(desconocida));

        assertTrue(abiertas.matches(ap("02:00:00:00:00:05", "Plaza", true)));
        assertTrue(protegidas.matches(ap("02:00:00:00:00:06", "Oficina", false)));
    }
}
