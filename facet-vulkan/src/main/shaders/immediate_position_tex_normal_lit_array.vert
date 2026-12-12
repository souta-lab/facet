#version 450

#extension GL_EXT_nonuniform_qualifier : enable

// Facet - the bindless-array lit variant of immediate_position_tex_records.vert for
// POSITION_TEX_NORMAL and POSITION_TEX_NORMAL_FLOAT: samples the lightmap from the shared
// BindlessDescriptorArray at set 0 via offset 220 (u_LightCoordPad.w) and forwards the diffuse
// index from offset 216 (u_LightCoordPad.z) to immediate_position_tex_array.frag.
struct DrawRecord {
    mat4 u_ProjectionMatrix;   // 0
    vec4 u_TexA;               // 64
    vec4 u_TexB;               // 80
    vec4 u_TexPad;             // 96
    vec4 u_AlphaColour;        // 112: x alpha reference, yzw the current glColor's rgb
    vec4 u_Light0Dir;          // 128
    vec4 u_Light1Dir;          // 144
    vec4 u_Ambient;            // 160
    vec4 u_Diffuse0;           // 176
    vec4 u_Diffuse1;           // 192
    vec4 u_LightCoordPad;      // 208: xy light-map coordinate, z diffuse index (216), w lightmap index (220)
    vec4 u_FogColor;           // 224
    vec4 u_FogParams;          // 240: x density, y start, z end, w mode + 8 * shape
};

layout(std430, set = 1, binding = 0) readonly buffer DrawRecords {
    DrawRecord records[];
};

layout(set = 0, binding = 0) uniform sampler2D u_Textures[];

layout(location = 0) in vec3 a_Position;
layout(location = 1) in vec2 a_TexCoord;
layout(location = 2) in vec3 a_Normal;

layout(location = 0) out vec2 v_TexCoord;
layout(location = 1) out vec4 v_Color;
layout(location = 2) out float v_FogDistance;
layout(location = 3) flat out vec4 v_Matte;
layout(location = 4) flat out vec4 v_FogColour;
layout(location = 5) flat out vec4 v_FogParams;
layout(location = 6) flat out int v_TextureIndex;
// The alpha reference a combine marker in u_AlphaColour.x displaced: record offset 104 (u_TexPad.z),
// the same slot the unlit array form forwards - immediate_position_tex_array.frag reads it at location 7.
layout(location = 7) flat out float v_CombineAlphaRef;

float facetFogDistance(vec4 clip, DrawRecord record) {
    float sx = record.u_Light0Dir.w;
    float sy = record.u_Light1Dir.w;
    vec3 eye = (sx != 0.0 && sy != 0.0)
            ? vec3(clip.x / sx, clip.y / sy, -clip.w)
            : vec3(0.0, 0.0, -clip.w);
    int selector = int(record.u_FogParams.w + 0.5);
    return (selector >> 3) == 2 ? abs(eye.z) : length(eye);
}

void main() {
    DrawRecord record = records[gl_InstanceIndex];
    v_TextureIndex = floatBitsToInt(record.u_LightCoordPad.z);
    v_TexCoord = a_TexCoord;
    float nLen2 = dot(a_Normal, a_Normal);
    vec3 n = nLen2 > 1e-12 ? a_Normal * inversesqrt(nLen2) : vec3(0.0);
    vec3 lit = record.u_Ambient.rgb
            + record.u_Diffuse0.rgb * max(dot(n, record.u_Light0Dir.xyz), 0.0)
            + record.u_Diffuse1.rgb * max(dot(n, record.u_Light1Dir.xyz), 0.0);
    int lightmapIndex = floatBitsToInt(record.u_LightCoordPad.w);
    vec3 lightmap = texture(u_Textures[nonuniformEXT(lightmapIndex)],
            (record.u_LightCoordPad.xy + 8.0) / 256.0).rgb;
    vec4 base = vec4(record.u_AlphaColour.y, record.u_AlphaColour.z, record.u_AlphaColour.w,
            record.u_TexPad.x);
    v_Color = vec4(clamp(base.rgb * lit, 0.0, 1.0) * lightmap, base.a);
    v_Matte = record.u_AlphaColour;
    v_CombineAlphaRef = record.u_TexPad.z;
    vec4 clip = record.u_ProjectionMatrix * vec4(a_Position, 1.0);
    v_FogDistance = (int(record.u_FogParams.w + 0.5) & 7) == 0 ? 0.0 : facetFogDistance(clip, record);
    v_FogColour = record.u_FogColor;
    v_FogParams = record.u_FogParams;
    gl_Position = clip;
}
