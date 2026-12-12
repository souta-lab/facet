#version 450

// Facet - the lit variant of immediate_position_tex_records.vert for POSITION_TEX_NORMAL and
// POSITION_TEX_NORMAL_FLOAT (BH-29): the colourless textured layouts vanilla's paintings, fireballs and
// fishing line arrive in, and the 32-byte float-normal mod layout with them. Same record head, varyings and
// fragment stage as the unlit form; the vertex stage additionally evaluates the fixed-function lighting from
// the vertex normal against the lit record block (lights at 128..207, light-map coordinate at 208, fog at
// 224/240) - the block the recorder attaches to exactly the layouts that carry a normal.
//
// The colour is the group's current colour, as the unlit colourless form computes it: the current glColor's
// rgb with the alpha the block's spare slot at 96 carries. The lighting multiplies that colour the way the
// fixed pipeline multiplies the material colour, clamped to [0,1] before the light map modulates.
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
    vec4 u_LightCoordPad;      // 208: xy the light-map coordinate, zw the bindless index (unused by this path)
    vec4 u_FogColor;           // 224
    vec4 u_FogParams;          // 240: x density, y start, z end, w mode + 8 * shape
};

layout(std430, set = 1, binding = 0) readonly buffer DrawRecords {
    DrawRecord records[];
};

layout(set = 0, binding = 1) uniform sampler2D u_Lightmap;

layout(location = 0) in vec3 a_Position;
layout(location = 1) in vec2 a_TexCoord;
layout(location = 2) in vec3 a_Normal;

layout(location = 0) out vec2 v_TexCoord;
layout(location = 1) out vec4 v_Color;
layout(location = 2) out float v_FogDistance;
layout(location = 3) flat out vec4 v_Matte;
layout(location = 4) flat out vec4 v_FogColour;
layout(location = 5) flat out vec4 v_FogParams;
layout(location = 6) flat out float v_CombineAlphaRef;

/**
 * The lit family's eye-space reconstruction, shared with immediate_tex_color_lit_records.vert: the block
 * carries the combined projection (P * MV) and no model view, so the eye position comes from the perspective
 * structure, with P00/P11 riding in the lighting payload's unused .w slots.
 */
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
    v_TexCoord = a_TexCoord;
    float nLen2 = dot(a_Normal, a_Normal);
    vec3 n = nLen2 > 1e-12 ? a_Normal * inversesqrt(nLen2) : vec3(0.0);
    vec3 lit = record.u_Ambient.rgb
            + record.u_Diffuse0.rgb * max(dot(n, record.u_Light0Dir.xyz), 0.0)
            + record.u_Diffuse1.rgb * max(dot(n, record.u_Light1Dir.xyz), 0.0);
    // The world light level: the same +8 texel-centre bias the ITEM lit shader documents - a raw light
    // coordinate of 0 must land on the centre of the light map's first texel, not on its corner.
    vec3 lightmap = texture(u_Lightmap, (record.u_LightCoordPad.xy + 8.0) / 256.0).rgb;
    vec4 base = vec4(record.u_AlphaColour.y, record.u_AlphaColour.z, record.u_AlphaColour.w,
            record.u_TexPad.x);
    v_Color = vec4(clamp(base.rgb * lit, 0.0, 1.0) * lightmap, base.a);
    v_Matte = vec4(record.u_TexPad.x, record.u_TexPad.y, record.u_TexPad.z, record.u_TexPad.w);
    vec4 clip = record.u_ProjectionMatrix * vec4(a_Position, 1.0);
    v_FogDistance = (int(record.u_FogParams.w + 0.5) & 7) == 0 ? 0.0 : facetFogDistance(clip, record);
    v_FogColour = record.u_FogColor;
    v_FogParams = record.u_FogParams;
    v_CombineAlphaRef = record.u_TexPad.z;
    gl_Position = clip;
}
