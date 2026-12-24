package org.soutalab.facet.shader.shaderpack.texture;

import lombok.Getter;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;

public abstract class CustomTextureData {
	CustomTextureData() {
	}

	@Getter
    public static final class PngData extends CustomTextureData {
		private final TextureFilteringData filteringData;
		private final byte[] content;

		public PngData(TextureFilteringData filteringData, byte[] content) {
			this.filteringData = filteringData;
			// Clone in and out: the producer's array (a fresh file read, or the
			// resource bridge's pngBytes) must not stay able to rewrite an
			// installed pack texture, and a getContent() holder must not either.
			// Null stays null, as before: every consumer already dereferences it.
			this.content = content == null ? null : content.clone();
		}

		public byte[] getContent() {
			return content == null ? null : content.clone();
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
			this.namespace = namespace;
			this.location = location;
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
			// Clone in and out, as in PngData: producer or accessor mutation
			// must not rewrite an installed raw texture. Null stays null.
			this.content = content == null ? null : content.clone();
			this.filteringData = filteringData;
			this.internalFormat = internalFormat;
			this.pixelFormat = pixelFormat;
			this.pixelType = pixelType;
		}

		public byte[] getContent() {
			return content == null ? null : content.clone();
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
