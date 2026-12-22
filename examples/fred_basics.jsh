// FRED in NJava (package njava.freddata): the examples of the Scilab fred toolbox (demo_fred.sce) and getFredData.m.
// Workbench: paste it into the console. Needs internet the first time (answers are cached for a day).
// No API key is needed; with a free key (fredaccount.stlouisfed.org/apikeys) you also get titles, units, notes and search:
//   FRED.setKey("your 32-character key", true);      // once: saved in your home folder for next sessions

// ===== Step 1: one series - M1 money stock, as in getFredData.m =====================
Table m1 = FRED.get("M1SL", "1960-01-01", "2000-12-31");                    // monthly levels
Table m1q = FRED.get("M1SL", "1960-01-01", "2000-12-31", "pca", "q");      // quarterly, annualised % change
System.out.println("M1SL: " + m1.rowCount() + " monthly values, " + m1q.rowCount() + " quarterly growth rates");

// ===== Step 2: real GDP growth and unemployment (quarterly) =========================
Table cyc = FRED.multi("growth=GDPC1 unemployment=UNRATE", "1990-01-01", "today", "pc1 lin", "q");
FRED.plot(cyc, "growth", "unemployment");

// ===== Step 3: the Treasury yield curve, monthly averages ===========================
Table y = FRED.multi("m3=DGS3MO y2=DGS2 y5=DGS5 y10=DGS10 y30=DGS30", "2000-01-01", "today", "", "m");
FRED.plot(y);
int last = y.rowCount() - 1;
System.out.println(String.format("Latest curve (%s): 3m %.2f  2y %.2f  5y %.2f  10y %.2f  30y %.2f", y.dateColumn("date").get(last),
    y.doubleColumn("m3").getDouble(last), y.doubleColumn("y2").getDouble(last), y.doubleColumn("y5").getDouble(last),
    y.doubleColumn("y10").getDouble(last), y.doubleColumn("y30").getDouble(last)));
DoubleColumn spread = y.doubleColumn("y10").subtract(y.doubleColumn("m3")).setName("spread 10y-3m");
Table ys = y.addColumns(spread);                  // the curve plus the spread
FRED.plot(ys, "spread 10y-3m");

// ===== Step 4: ALFRED - GDP growth as published in November 2008 vs today ===========
FredSeries v = FRED.series("GDPC1", "2007-01-01", "2009-12-31", "pca", "", "", "2008-11-30", "");
FredSeries now = FRED.series("GDPC1", "2007-01-01", "2009-12-31", "pca", "", "", "", "");
for (int i = 0; i < v.size(); i++) if (v.dates[i].toString().equals("2008-07-01"))
    System.out.println(String.format("Real GDP growth 2008 Q3: %.1f%% as published on 30 Nov 2008, %.1f%% today", v.data[i], now.data[i]));

// ===== Step 5: one series for every OECD country (getOECDFredData.m) ================
// harmonised unemployment rates, quarterly; about 30 downloads, so it takes a little while the first time
Table u = FRED.oecd("LRHUTTTT", "Q156S", 1, "2005-01-01", "today");
FRED.plot(u, "US", "DE", "FR", "GB", "JP", "ES");

// ===== Step 6: save to CSV ==========================================================
FRED.writeCsv(ys, "output/fred_yields.csv");

// ===== Step 7: with an API key - search and descriptions ============================
if (FRED.hasKey()) {
    FRED.search("30-year fixed mortgage rate", 5);
    FRED.info("UNRATE");
} else System.out.println("No FRED API key: FRED.search and FRED.info need one (free). Everything above worked without it.");
