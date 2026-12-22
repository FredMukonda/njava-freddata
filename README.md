# njava-freddata

**FRED data (St. Louis Fed): series, several series side by side, OECD panels**, a package for [NJava](https://github.com/FredMukonda), the pure-Java econometrics platform.

The Java version of the Scilab fred toolbox: reads FRED series with frequency aggregation and units, searches the catalogue, and gets one series for every OECD country. An API key is optional.

## Install

In the NJava Workbench (or the `njava` console), type:

```java
xenoInstall("freddata");
```

NJava downloads this repository, puts it in `NJava\library\freddata` and loads it.
A given release: `xenoInstall("freddata@1.0.0")`. Later: `update("freddata")`, `uninstall("freddata")`, `packageHelp("freddata")`.

## Examples

- `fred_basics`: open it with `/open library/freddata/examples/fred_basics.jsh`
- `fred_taylor_rule`: open it with `/open library/freddata/examples/fred_taylor_rule.jsh`

## FRED data: package `njava.freddata`

`FRED` reads FRED and ALFRED, the economic database of the Federal Reserve Bank of St. Louis (800,000+ US and
international series), into tables. It is the Java version of the Scilab **fred** toolbox (and of Robert Kirkby's
MATLAB getFredData.m / getOECDFredData.m), with the same options. No key is needed: without one the data come from the
keyless download (fred.stlouisfed.org/graph/fredgraph.csv). A free API key (fredaccount.stlouisfed.org/apikeys) adds
titles, units, notes, ALFRED vintage ranges and search. Answers are kept a day in `~/.njava/fred`.

```java
Table r = FRED.get("FEDFUNDS", "1980-01-01", "today", "", "q");          // quarterly average
Table m = FRED.multi("ffr=FEDFUNDS infl=GDPDEF gdp=GDPC1 pot=GDPPOT", "1960", "today", "lin pc1 lin lin", "q");
FredSeries d = FRED.series("UNRATE", "2000-01-01", "today");             // d.title d.units d.dates d.data d.time()
FredSeries v = FRED.series("GDPC1", "2007", "2009", "pca", "", "", "2008-11-30", "");   // ALFRED vintage
Table u = FRED.oecd("LRHUTTTT", "Q156S", 1, "2005", "today");             // every OECD country
FRED.plot(m, "ffr");  FRED.between(m, "1980", "2006-12-31");  FRED.complete(m);  FRED.writeCsv(m, "output/m.csv");
FRED.setKey("your key", true);  FRED.search("mortgage rate");  FRED.info("GDPC1");    // with a key
```

Options (FRED codes): units lin, chg, ch1, pch, pc1, pca, cch, cca, log; frequency d, w, bw, m, q, sa, a (only to go
lower than the native one); aggregation avg, sum, eop. Dates: "2018-01-31", "1-Jan-2018", "31-01-2018", "2018",
"2018Q3", "today". Tables have columns date, time (decimal year, for charts and trends) and one per series.
getFredData(...) and getOECDFredData(...) are there with the MATLAB argument order. FRED.refresh() empties the cache,
FRED.quiet(true) stops the reports, FRED.verbose(true) prints the URLs (key masked).
This product uses the FRED(R) API but is not endorsed or certified by the Federal Reserve Bank of St. Louis.
Examples: `examples/jshell/fred_basics.jsh` and `examples/jshell/fred_taylor_rule.jsh`.

## For the author: changing the package

1. Edit the sources in `src/njava/freddata/`.
2. Build `jar/freddata.jar`: `build.bat` (Windows; it finds NJava next to this folder or one level up, or set `NJAVA`), or in NJava: `njava.Pkg.build("C:/.../njava-freddata")`.
3. Raise `Version` in `DESCRIPTION`, commit and push. To publish a release, create the tag `v<version>` on GitHub.
