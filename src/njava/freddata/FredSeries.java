package njava.freddata;

import njava.Out;
import tech.tablesaw.api.DateColumn;
import tech.tablesaw.api.DoubleColumn;
import tech.tablesaw.api.Table;

import java.time.LocalDate;

/**
 * One FRED (or ALFRED) series with its description, as returned by {@link FRED#series} and
 * {@link FRED#getFredData}: the Java counterpart of the struct of getFredData.m / the Scilab fred toolbox.
 * <pre>
 *   FredSeries d = FRED.series("UNRATE", "1990-01-01", "today");
 *   d.title  d.units  d.frequency  d.dates  d.data  d.time()  d.table()  d.plot()
 * </pre>
 * The text fields (title, units, notes, release, source...) are filled only when an API key is set
 * ({@link FRED#setKey}); without a key the data come from the keyless fredgraph.csv download.
 */
public final class FredSeries {
    /** Series id, e.g. "GDPC1". */
    public final String id;
    /** Title, seasonal adjustment, frequency, units (API key needed; "" otherwise). */
    public String title = "", seasonalAdjustment = "", frequency = "", units = "";
    /** Release name and source link (API key needed). */
    public String release = "", source = "";
    /** First to last observation, last update and FRED's notes. */
    public String dateRange = "", lastUpdated = "", notes = "";
    /** "api" (FRED API with a key) or "fredgraph" (keyless download). */
    public String mode = "";
    /** Observation dates. */
    public LocalDate[] dates = new LocalDate[0];
    /** Values (NaN where FRED has no value). */
    public double[] data = new double[0];
    /** ALFRED vintage of each row (null in keyless mode). */
    public LocalDate[] realtimeStart, realtimeEnd;

    boolean stale = false;

    FredSeries(String id) { this.id = id; }

    /** Number of observations. */
    public int size() { return data.length; }

    /** The dates as decimal years (1990.0, 1990.25, ...), handy as the x axis of a chart or for a trend. */
    public double[] time() { return FRED.decYear(dates); }

    /** The series as a table: date, time (decimal year) and one value column named by the id. */
    public Table table() {
        DateColumn d = DateColumn.create("date");
        DoubleColumn t = DoubleColumn.create("time"), v = DoubleColumn.create(id);
        for (int i = 0; i < data.length; i++) { d.append(dates[i]); t.append(FRED.decYear(dates[i])); v.append(data[i]); }
        return Table.create(id, d, t, v);
    }

    /** The last value that is not missing (NaN when there is none). */
    public double last() {
        for (int i = data.length - 1; i >= 0; i--) if (!Double.isNaN(data[i])) return data[i];
        return Double.NaN;
    }

    /** Line chart of the series in the Plots pane. */
    public org.knowm.xchart.XYChart plot() { return FRED.plot(table(), id); }

    /** Prints the description and a short summary of the data. */
    public void summary() { Out.print(FRED.seriesReport(this)); }

    @Override public String toString() {
        return "FredSeries " + id + (title.isEmpty() ? "" : " (" + title + ")") + ", " + data.length + " observations"
                + (dateRange.isEmpty() ? "" : ", " + dateRange);
    }
}
