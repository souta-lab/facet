package org.soutalab.facet.shader.texture.mipmap;

/**
 * A minimal CPU-side RGBA pixel buffer for mipmap generation, replacing the Angelica
 * {@code NativeImage} compat type the generators were absorbed with. That type extends
 * {@code BufferedImage} and drags in GL texture download machinery; the generators only
 * ever need dimensions and per-pixel access, so this class is exactly that surface.
 *
 * <p>Pixel ints use the ABGR packing the mipmap blend functions are written against:
 * alpha in bits 24-31, blue in bits 16-23, green in bits 8-15, red in bits 0-7.
 * {@link #combine}, the channel extractors, and the pixel accessors all share this one
 * packing, so a blend round-trip is channel-exact.
 */
public final class PixelImage {
	private final int width;
	private final int height;
	private final int[] pixels;

	/**
	 * @param useAlpha accepted for parity with the replaced type's constructor; every
	 *                 pixel always carries an alpha channel here, so it changes nothing.
	 */
	public PixelImage(int width, int height, boolean useAlpha) {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("Image dimensions must be positive: " + width + "x" + height);
		}
		// The pixel table is one int per declared pixel, so a dimension
		// pair whose product overflows int froze a table smaller than
		// the dimensions claim (65536x65536 wrapped to a zero-length
		// table, 100000x100000 to a negative size): every access then
		// died unnamed, or read a table that never held the image.
		// Refuse the pair where the table is built; real textures and
		// sprites are orders of magnitude below this.
		if ((long) width * height > Integer.MAX_VALUE) {
			throw new IllegalArgumentException(
					"Image dimensions too large for a pixel table: " + width + "x" + height);
		}
		this.width = width;
		this.height = height;
		this.pixels = new int[width * height];
	}

	/**
	 * The table index of one pixel, refusing a coordinate outside the
	 * declared dimensions by name. The flat {@code y * width + x} index
	 * alone wraps: {@code (width, 0)} silently read or wrote the first
	 * pixel of the next row, and {@code (-1, 1)} the last pixel of the
	 * previous one, so an out-of-range coordinate desynced from the
	 * pixel it named instead of failing. Every production caller loops
	 * inside the dimensions it built the image with.
	 */
	private int index(int x, int y) {
		if (x < 0 || x >= width || y < 0 || y >= height) {
			throw new IllegalArgumentException(
					"Pixel coordinate outside the image: (" + x + ", " + y + ") in "
							+ width + "x" + height);
		}
		return y * width + x;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public int getPixelRGBA(int x, int y) {
		return pixels[index(x, y)];
	}

	public void setPixelRGBA(int x, int y, int rgba) {
		pixels[index(x, y)] = rgba;
	}

	public static int combine(int alpha, int blue, int green, int red) {
		return (alpha & 255) << 24 | (blue & 255) << 16 | (green & 255) << 8 | (red & 255);
	}

	public static int getA(int pixel) {
		return pixel >> 24 & 255;
	}

	public static int getB(int pixel) {
		return pixel >> 16 & 255;
	}

	public static int getG(int pixel) {
		return pixel >> 8 & 255;
	}

	public static int getR(int pixel) {
		return pixel & 255;
	}
}
