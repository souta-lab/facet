package org.soutalab.facet.shader.shaderpack.texture;

import lombok.Getter;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;

import java.util.Objects;

/**
 * A pack custom texture's declared data.
 * <p>
 * Ownership contract for the {@code byte[]} content in {@link PngData} and
 * {@link RawData}: the constructor <em>takes ownership</em> of the array.
 * The producer must not retain or mutate it after handoff, and
 * {@code getContent()} answers a <em>borrowed read-only view</em> - consumers
 * must not mutate what it returns. Nothing is cloned: every in-tree producer
 * hands over a fresh array it does not retain ({@code Files.readAllBytes} for
 * pack PNG/raw files, the resource bridge for resource locations), and every
 * consumer only reads, at pack-load time (decode, length checks, upload).
 * Copying whole textures in and out would buy protection against a mutator
 * that does not exist in-tree at load-time memory, GC and cache cost, with no
 * frame-time benefit. If a future producer is genuinely untrusted or retains
 * its array, clone once at that boundary rather than at every layer.
 */
public abstract class CustomTextureData {
	CustomTextureData() {
	}

	@Getter
    public static final class PngData extends CustomTextureData {
		private final TextureFilteringData filteringData;
		private final byte[] content;

		public PngData(TextureFilteringData filteringData, byte[] content) {
			// ShaderPack only ever hands over the mcmeta filtering it
			// built and bytes it read (or the resource bridge's fresh
			// array), and the cap accounting dereferences the content
			// length unconditionally. Refuse a null part here, naming
			// it, instead of freezing an entry that dies unnamed when
			// the pack's texture bytes are totalled or uploaded. The
			// array itself is still taken over, never cloned (see the
			// ownership contract above).
			this.filteringData = Objects.requireNonNull(filteringData, "filteringData");
			this.content = Objects.requireNonNull(content, "content");
		}

    }

	public static final class LightmapMarker extends CustomTextureData {
		@Override
		public boolean equals(Object obj) {
			return obj.getClass() == this.getClass();
		}

		@Override
		public int hashCode() {
			return 33;
		}
	}

	@Getter
    public static final class ResourceData extends CustomTextureData {
        private final String namespace;
        private final String location;

		public ResourceData(String namespace, String location) {
			// Only built from the two halves of a resource location
			// the parser already split, so neither half is ever null;
			// a null half froze in as a marker no lookup could match
			// and the sampler silently fell to the white fallback.
			this.namespace = Objects.requireNonNull(namespace, "namespace");
			this.location = Objects.requireNonNull(location, "location");
		}

    }

	@Getter
	public abstract static class RawData extends CustomTextureData {
		private final byte[] content;
		private final TextureFilteringData filteringData;
		private final InternalTextureFormat internalFormat;
		private final PixelFormat pixelFormat;
		private final PixelType pixelType;

		protected RawData(byte[] content, TextureFilteringData filteringData, InternalTextureFormat internalFormat, PixelFormat pixelFormat, PixelType pixelType) {
			// ShaderPack only ever hands over bytes it read, the
			// mcmeta filtering it built, and the formats a
			// RawDefinition already refused to freeze null. Refuse a
			// null part here, naming it, instead of freezing an
			// entry that dies unnamed at cap accounting or upload.
			// The array itself is still taken over, never cloned
			// (see the ownership contract above).
			this.content = Objects.requireNonNull(content, "content");
			this.filteringData = Objects.requireNonNull(filteringData, "filteringData");
			this.internalFormat = Objects.requireNonNull(internalFormat, "internalFormat");
			this.pixelFormat = Objects.requireNonNull(pixelFormat, "pixelFormat");
			this.pixelType = Objects.requireNonNull(pixelType, "pixelType");
		}
	}

	@Getter
    public static final class RawData1D extends RawData {
		private final int sizeX;

		public RawData1D(byte[] content, TextureFilteringData filteringData, InternalTextureFormat internalFormat, PixelFormat pixelFormat, PixelType pixelType, int sizeX) {
			super(content, filteringData, internalFormat, pixelFormat, pixelType);

			this.sizeX = sizeX;
		}

    }

	@Getter
    public static class RawData2D extends RawData {
		private final int sizeX;
		private final int sizeY;

		public RawData2D(byte[] content, TextureFilteringData filteringData, InternalTextureFormat internalFormat, PixelFormat pixelFormat, PixelType pixelType, int sizeX, int sizeY) {
			super(content, filteringData, internalFormat, pixelFormat, pixelType);

			this.sizeX = sizeX;
			this.sizeY = sizeY;
		}

    }

	@Getter
    public static final class RawData3D extends RawData {
		private final int sizeX;
		private final int sizeY;
		private final int sizeZ;

		public RawData3D(byte[] content, TextureFilteringData filteringData, InternalTextureFormat internalFormat, PixelFormat pixelFormat, PixelType pixelType, int sizeX, int sizeY, int sizeZ) {
			super(content, filteringData, internalFormat, pixelFormat, pixelType);

			this.sizeX = sizeX;
			this.sizeY = sizeY;
			this.sizeZ = sizeZ;
		}

    }

	public static final class RawDataRect extends RawData2D {
		public RawDataRect(byte[] content, TextureFilteringData filteringData, InternalTextureFormat internalFormat, PixelFormat pixelFormat, PixelType pixelType, int sizeX, int sizeY) {
			super(content, filteringData, internalFormat, pixelFormat, pixelType, sizeX, sizeY);
		}
	}
}
