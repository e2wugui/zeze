package GameSim;

/**
 * Deterministic Zipf distribution sampler backed by a precomputed CDF table.
 * Supports skew parameter {@code s > 0} over indices {@code 0..n-1}.
 */
public final class ZipfGenerator {
	private final int n;
	private final double[] cdf;

	public ZipfGenerator(int n, double s) {
		if (n <= 0)
			throw new IllegalArgumentException("n must be > 0, got " + n);
		if (!(s >= 0.0))
			throw new IllegalArgumentException("s must be >= 0, got " + s);
		this.n = n;
		this.cdf = new double[n];
		double sum = 0.0;
		for (int i = 1; i <= n; i++) {
			sum += 1.0 / Math.pow(i, s);
			cdf[i - 1] = sum;
		}
		for (int i = 0; i < n; i++)
			cdf[i] /= sum;
		cdf[n - 1] = 1.0;
	}

	public int size() {
		return n;
	}

	/** Maps a uniform value {@code u} in {@code [0, 1)} to {@code 0..n-1}. */
	public int sample(double u) {
		int lo = 0;
		int hi = n - 1;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (cdf[mid] < u)
				lo = mid + 1;
			else
				hi = mid;
		}
		return lo;
	}
}
