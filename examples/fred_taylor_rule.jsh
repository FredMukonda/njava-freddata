// The Taylor rule with REAL US quarterly data from FRED (package njava.freddata), estimated by Bayesian
// methods as in Murakami, "Bayesian Estimation of VAR and DSGE Models" (Oxford notes, 2021), sections 3.1.1
// and 3.3.3: the Federal Funds Rate on inflation and the output gap, 1980Q1-2006Q4.
// Workbench: paste it into the console (or File > Open, then Run). Text console: /open examples/jshell/fred_taylor_rule.jsh
// Needs internet the first time (FRED answers are then cached for a day). No API key is needed.
//
// Taylor (1993):  r = pi + 0.5 (pi - 2) + 0.5 x + 2   =>   r_t = 1 + 1.5 pi_t + 0.5 x_t
//   r  = Federal Funds Rate, quarterly average                    FRED id FEDFUNDS
//   pi = inflation, GDP deflator, % change on a year ago          FRED id GDPDEF  (units "pc1")
//   x  = output gap, 100 (real GDP - potential) / potential       FRED ids GDPC1 and GDPPOT (CBO potential)
//
// Priors (book): "Taylor prior" b ~ N((1, 1.5, 0.5), diag(0.25, 0.09, 0.04)),
//                "diffuse prior" N(0, very large variance),  "bad prior" N(0, 0.0025),
//                sigma^2 ~ IG(alpha = 0.001, beta = 0.001), and a tight IG(1000, 1).
// In NJava: m.coefPrior(means, variances) and m.variancePrior(shape, s) with s = 1 / beta, so
//   book IG(0.001, 0.001) -> variancePrior(0.001, 1000);   book IG(1000, 1) -> variancePrior(1000, 1)

// ===== Step 1: download the four series from FRED ===================================
// one call: names on the left of "=", units one per series ("lin" = levels), all quarterly ("q")
// (optional: FRED.setKey("your free key", true) once adds FRED's titles and units to the reports)
Table raw = FRED.multi("ffr=FEDFUNDS infl=GDPDEF gdp=GDPC1 pot=GDPPOT", "1960-01-01", "today", "lin pc1 lin lin", "q");
Table us0 = FRED.complete(raw);                       // drop quarters where a series is missing (GDPPOT runs into the future)
Data.show(us0, 5);

// ===== Step 2: the output gap, and the estimation sample 1980Q1-2006Q4 ==============
DoubleColumn gapCol = us0.doubleColumn("gdp").subtract(us0.doubleColumn("pot")).divide(us0.doubleColumn("pot")).multiply(100).setName("gap");
Table us = us0.addColumns(gapCol);                 // the data plus the gap column
Table est = FRED.between(us, "1980-01-01", "2006-12-31");
double[] time = Data.col(est, "time"), r = Data.col(est, "ffr"), pi = Data.col(est, "infl"), gap = Data.col(est, "gap");
int n = r.length;
System.out.println("Estimation sample: " + est.dateColumn("date").get(0) + " to " + est.dateColumn("date").get(n - 1) + ", " + n + " quarters");
Plot.show(Plot.lines("United States 1980-2006: Federal Funds Rate, inflation and output gap", "year", "%", time,
                     new String[]{"Fed Funds Rate", "inflation (GDP deflator)", "output gap (CBO)"}, r, pi, gap));

// ===== Step 3: OLS / maximum likelihood (book eq. 16) ===============================
String[] xn = {"inflation", "gap"};
Ols ols = Ols.fit("Fed Funds Rate", r, xn, pi, gap);
ols.summary();

// ===== Step 4: the Taylor prior with sigma^2 KNOWN (book eq. 12-14, exact posterior) =
// posterior: b | y ~ N(bbar, Obar),  Obar = (O0^-1 + X'X / s2)^-1,  bbar = Obar (O0^-1 b0 + X'y / s2)
double[] b0 = {1, 1.5, 0.5}, v0 = {0.25, 0.09, 0.04};
double s2 = 0;
for (double e : ols.residuals) s2 += e * e;
s2 /= (n - 3);                                                   // sigma^2 fixed at the OLS estimate
double[][] X = new double[n][];
for (int i = 0; i < n; i++) X[i] = new double[]{1, pi[i], gap[i]};
RealMatrix Xm = new Array2DRowRealMatrix(X), XtX = Xm.transpose().multiply(Xm);
RealVector Xty = Xm.transpose().operate(new ArrayRealVector(r));
RealMatrix prec = XtX.scalarMultiply(1 / s2);
RealVector rhs = Xty.mapDivide(s2);
for (int j = 0; j < 3; j++) { prec.addToEntry(j, j, 1 / v0[j]); rhs.addToEntry(j, b0[j] / v0[j]); }
RealMatrix Obar = new LUDecomposition(prec).getSolver().getInverse();
RealVector bbar = Obar.operate(rhs);
String[] cn = {"constant", "inflation", "gap"};
for (int j = 0; j < 3; j++) {
    double sd = Math.sqrt(Obar.getEntry(j, j));
    System.out.println(String.format("%-10s posterior median %6.3f   95%% band (%6.3f, %6.3f)   [prior %4.2f, OLS %6.3f]",
        cn[j], bbar.getEntry(j), bbar.getEntry(j) - 1.96 * sd, bbar.getEntry(j) + 1.96 * sd, b0[j], ols.beta[j]));
}

// ===== Step 5: sigma^2 UNKNOWN - Gibbs sampler (book section 3.3.3) =================
// Taylor prior for b, diffuse IG(0.001, 0.001) for sigma^2
Mcmc base = Mcmc.draws(30000).burnIn(5000).seed(1).dependent("Fed Funds Rate");
Mcmc good = base.coefPrior(b0, v0).variancePrior(0.001, 1000);
Posterior pg = Bayes.linear(good, r, xn, pi, gap);
pg.table();

// ===== Step 6: alternative priors (book Table 2) ====================================
// Taylor rule (the prior itself), OLS, "good" Taylor prior, "diffuse" prior, "bad" prior
Posterior pd = Bayes.linear(base.coefPrior(new double[]{0, 0, 0}, new double[]{1e6, 1e6, 1e6}).variancePrior(0.001, 1000).quiet(), r, xn, pi, gap);
Posterior pb = Bayes.linear(base.coefPrior(new double[]{0, 0, 0}, new double[]{0.0025, 0.0025, 0.0025}).variancePrior(0.001, 1000).quiet(), r, xn, pi, gap);
StringColumn pr = StringColumn.create("prior");
StringColumn[] cc = {StringColumn.create("b1 (constant)"), StringColumn.create("b2 (inflation)"), StringColumn.create("b3 (gap)")};
pr.append("Taylor rule"); for (int j = 0; j < 3; j++) cc[j].append(String.format("%.2f", b0[j]));
double tc = new TDistribution(n - 3).inverseCumulativeProbability(0.975);
pr.append("ML/OLS");
for (int j = 0; j < 3; j++) cc[j].append(String.format("%.2f (%.2f,%.2f)", ols.beta[j], ols.beta[j] - tc * ols.se[j], ols.beta[j] + tc * ols.se[j]));
String[] lab = {"\"Good prior\"", "\"Diffuse prior\"", "\"Bad prior\""};
Posterior[] ps = {pg, pd, pb};
for (int q = 0; q < 3; q++) {
    pr.append(lab[q]);
    for (int j = 0; j < 3; j++) {
        double[] h = ps[q].hpd(cn[j]);
        cc[j].append(String.format("%.2f (%.2f,%.2f)", ps[q].median(cn[j]), h[0], h[1]));
    }
}
Data.show(Table.create("Taylor rule under alternative priors (median, 95% band)", pr, cc[0], cc[1], cc[2]));

// ===== Step 7: a TIGHT prior on sigma^2, IG(1000, 1) (book p. 25) ===================
// A tiny prior error variance says "trust the data": the posterior for b moves to OLS
Posterior pt = Bayes.linear(base.coefPrior(b0, v0).variancePrior(1000, 1).quiet(), r, xn, pi, gap);
for (String k : cn) {
    double[] h = pt.hpd(k);
    System.out.println(String.format("IG(1000,1) prior: %-10s median %6.3f  (%6.3f, %6.3f)   OLS %6.3f",
                                     k, pt.median(k), h[0], h[1], ols.beta[Arrays.asList(cn).indexOf(k)]));
}

// ===== Step 8: does the Fed follow the Taylor principle (b2 > 1)? ===================
// b2 > 1: the real interest rate rises when inflation rises, which stabilises inflation
for (int q = 0; q < 3; q++) {
    double[] d = ps[q].draws("inflation");
    System.out.println(String.format("%-16s Pr(b2 > 1 | data) = %.3f", lab[q], Arrays.stream(d).filter(v -> v > 1).count() / (double) d.length));
}
// prior and posterior of b2 in one chart
double[] d2 = pg.draws("inflation");
int nb = 60;
double lo = 0.6, hi = 2.4, bw = (hi - lo) / nb;
double[] bx = new double[nb], post = new double[nb], prior = new double[nb];
for (double v : d2) { int b = (int) ((v - lo) / bw); if (b >= 0 && b < nb) post[b] += 1 / (d2.length * bw); }
for (int b = 0; b < nb; b++) { bx[b] = lo + (b + 0.5) * bw; prior[b] = Rng.dnorm((bx[b] - 1.5) / 0.3) / 0.3; }
Plot.show(Plot.lines("Inflation response b2: Taylor prior and posterior", "b2", "density", bx,
                     new String[]{"prior N(1.5, 0.09)", "posterior"}, prior, post));

// ===== Step 9: the estimated rule against the actual Fed Funds Rate, 1980 to today ===
// After 2008 the rule asks for negative rates the Fed could not set (the zero lower bound)
double[] tAll = Data.col(us, "time"), rAll = Data.col(us, "ffr"), piAll = Data.col(us, "infl"), xAll = Data.col(us, "gap");
List<Integer> since = new ArrayList<>();
for (int i = 0; i < tAll.length; i++) if (tAll[i] >= 1980) since.add(i);
int m = since.size();
double[] tt = new double[m], ra = new double[m], fitB = new double[m], taylor = new double[m];
for (int a = 0; a < m; a++) {
    int i = since.get(a);
    tt[a] = tAll[i]; ra[a] = rAll[i];
    fitB[a] = pg.median("constant") + pg.median("inflation") * piAll[i] + pg.median("gap") * xAll[i];
    taylor[a] = 1 + 1.5 * piAll[i] + 0.5 * xAll[i];
}
Plot.show(Plot.lines("Fed Funds Rate: actual, Bayesian rule (fit to 1980-2006) and Taylor (1993)", "year", "%", tt,
                     new String[]{"actual", "Bayesian rule", "Taylor 1993"}, ra, fitB, taylor));
int zlb = 0;
for (int a = 0; a < m; a++) if (tt[a] >= 2009 && tt[a] < 2016 && fitB[a] < 0) zlb++;
System.out.println("Quarters 2009-2015 where the estimated rule asks for a NEGATIVE rate: " + zlb);

// ===== Step 10: extension - interest-rate smoothing =================================
// r_t = c + rho r_(t-1) + a pi_t + b x_t: the long-run responses are a/(1-rho) and b/(1-rho).
// Prior: rho ~ N(0.5, 0.04) and the short-run responses are the Taylor ones scaled by (1 - rho) = 0.5.
// Quarterly data: the lagged rate is the previous quarter (1979Q4-2006Q3)
int first = since.get(0);
double[] rl = new double[n];
for (int a = 0; a < n; a++) rl[a] = rAll[first + a - 1];
Posterior psm = Bayes.linear(base.coefPrior(new double[]{0.5, 0.5, 0.75, 0.25}, new double[]{0.25, 0.04, 0.09, 0.04}).variancePrior(0.001, 1000).quiet(),
                             r, new String[]{"r(t-1)", "inflation", "gap"}, rl, pi, gap);
psm.table();
double[] rho = psm.draws("r(t-1)"), aa = psm.draws("inflation"), bb = psm.draws("gap");
double[] lrPi = new double[rho.length], lrX = new double[rho.length];
for (int i = 0; i < rho.length; i++) { lrPi[i] = aa[i] / (1 - rho[i]); lrX[i] = bb[i] / (1 - rho[i]); }
double[] hPi = Hpd.sim(lrPi, 0.05), hX = Hpd.sim(lrX, 0.05);
Arrays.sort(lrPi); Arrays.sort(lrX);
System.out.println(String.format("Long-run inflation response a/(1-rho): median %.3f  (95%% HPD %.3f, %.3f)", lrPi[lrPi.length / 2], hPi[0], hPi[1]));
System.out.println(String.format("Long-run gap response       b/(1-rho): median %.3f  (95%% HPD %.3f, %.3f)", lrX[lrX.length / 2], hX[0], hX[1]));

// ===== Step 11: before and after Volcker (1965-1979 vs 1987-2006) ===================
// The classic comparison (Clarida, Gali and Gertler 2000): did the Fed respond less than one-for-one
// to inflation in the 1970s? Same Taylor prior, two samples.
String[][] periods = {{"1965-01-01", "1979-06-30"}, {"1987-07-01", "2006-12-31"}};
for (String[] pp : periods) {
    Table sub = FRED.between(us, pp[0], pp[1]);
    Posterior ph = Bayes.linear(base.coefPrior(b0, v0).variancePrior(0.001, 1000).quiet(),
                                Data.col(sub, "ffr"), xn, Data.col(sub, "infl"), Data.col(sub, "gap"));
    double[] dh = ph.draws("inflation"), hh = ph.hpd("inflation");
    System.out.println(String.format("%s to %s (%3d quarters): b2 median %.2f (95%% HPD %.2f, %.2f), Pr(b2 > 1) = %.3f",
        pp[0], pp[1], sub.rowCount(), ph.median("inflation"), hh[0], hh[1], Arrays.stream(dh).filter(v -> v > 1).count() / (double) dh.length));
}

// ===== Step 12: convergence and posterior plots (Taylor prior, 1980-2006) ===========
pg.convergence();
pg.plot("inflation", "gap");

// ===== Step 13: save the data =======================================================
FRED.writeCsv(us, "output/fred_taylor_data.csv");
