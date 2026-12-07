#version 450

// Facet - the unit-1 sampling variant of immediate_tex_color_records.vert (q-facet-v040-0721).
//
// A retained POSITION_TEX_COLOR group offered while texture unit 1 carries a bound, enabled texture
// (vanilla's cloud colour texture is the measured case: a 1x1 COLOR_TEX on unit 1) must modulate the
// vertex colour by that texture, as GL's unit-1 stage does. The plain records vertex never samples
// unit 1, so the modulation was dropped and the clouds drew unmodulated at every time of day. This
// variant declares the unit-1 texture at set 0 binding 1 (the pair-descriptor seat the lit family
// uses) and samples it in the vertex stage at the coordinate the record carries at offset 208 -
// the pair the game set for the draw, converted with the same (coord + 8) / 256 texel-centre rule
// the lit family uses. The fragment stage is the shared immediate_tex_color_records.frag.
//
// The immediate path draws about two hundred groups a frame, and a frame's groups use only 61-69 distinct materials: the
// push block - and with it one vkCmdPushConstants plus one draw - is paid per group even when consecutive groups agree on
// everything except their matrices. This variant takes the same block from a storage buffer instead, indexed by
// gl_InstanceIndex, so a run of groups that agree on material can be recorded as one indirect command per group with the
// record index as its firstInstance - no push per group, and the CPU only writes records.
//
// The struct mirrors the push layout of immediate_tex_color.vert byte for byte: 0 matrix, 64/80/96 the texture affines
// and pad, 112 the alpha reference and the current colour, 128..207 the fog block. The offset comments are the contract
// with the writer (facet$writeDrawRecord).
struct DrawRecord {
    mat4 u_ProjectionMatrix;   // 0: projection alone - the model view is baked into the positions
    vec4 u_TexA;               // 64
    vec4 u_TexB;               // 80
    vec4 u_TexPad;             // 96
    vec4 u_AlphaColour;        // 112: x alpha reference, yzw the current glColor's rgb
    vec4 u_FogColor;           // 128
    vec4 u_FogParams;          // 144: x density, y start, z end, w mode + 8 * shape
    vec4 u_FogRow0;            // 160
    vec4 u_FogRow1;            // 176
    vec4 u_FogRow2;            // 192
    vec4 u_RecordPad;          // 208: padding to the array's 256-byte stride, which the lit family needs for its
                               // light coordinates (208), the record writer's bindless index (216) and its fog block
                               // (224/240). The unlit block ends at 208 and reads none of this.
    vec4 u_RecordPad2;         // 224
    vec4 u_RecordPad3;         // 240
};

// Set 1, not set 0: set 0 is the per-texture pair the immediate path already writes (binding 0 the texture, binding 1
// the light map), and those sets are created per texture. Keeping the records in their own set means one set bound once
// per window, and the per-texture sets stay exactly as they are.
layout(std430, set = 1, binding = 0) readonly buffer DrawRecords {
    DrawRecord records[];
};

// Set 0 binding 1: the texture bound on GL texture unit 1 for this group, beside the unit-0 texture
// at binding 0 the shared fragment stage samples.
layout(set = 0, binding = 1) uniform sampler2D u_Unit1Texture;

layout(location = 0) in vec3 a_Position;
layout(location = 1) in vec2 a_TexCoord;
layout(location = 2) in vec4 a_Color;

layout(location = 0) out vec2 v_TexCoord;
layout(location = 1) out vec4 v_Color;
layout(location = 2) out float v_FogDistance;
// Per record, not per run: the alpha reference, the current colour, the alpha-test selector and the fog block all vary
// between the groups a run merges, so they travel with the record instead of the run's push constants.
layout(location = 3) flat out vec4 v_AlphaColour;
layout(location = 4) flat out vec4 v_Matte;
layout(location = 5) flat out vec4 v_FogColour;
layout(location = 6) flat out vec4 v_FogParams;

/** The fog coordinate in eye space, the same computation the push-block variant performs. */
float facetFogDistance(in DrawRecord record, vec3 position) {
    vec3 eye = vec3(dot(position, record.u_FogRow0.xyz) + record.u_FogRow0.w,
                    dot(position, record.u_FogRow1.xyz) + record.u_FogRow1.w,
                    dot(position, record.u_FogRow2.xyz) + record.u_FogRow2.w);
    int selector = int(record.u_FogParams.w + 0.5);
    return (selector >> 3) == 2 ? abs(eye.z) : length(eye);
}

void main() {
    DrawRecord record = records[gl_InstanceIndex];
    if (record.u_TexB.z > 0.5) {
        v_TexCoord = vec2(record.u_TexA.x * a_TexCoord.x + record.u_TexA.z * a_TexCoord.y + record.u_TexB.x,
                record.u_TexA.y * a_TexCoord.x + record.u_TexA.w * a_TexCoord.y + record.u_TexB.y);
    } else {
        v_TexCoord = a_TexCoord;
    }
    // GL's unit-1 stage modulates the vertex colour by the unit-1 texture at the record's coordinate
    // (offset 208, the slot the unlit layout leaves as padding). A 1x1 colour texture makes the
    // sample coordinate-independent, which is the cloud case; a larger unit-1 texture samples at
    // the coordinate the game set, as GL would.
    v_Color = vec4(a_Color.rgb * texture(u_Unit1Texture, (record.u_RecordPad.xy + 8.0) / 256.0).rgb, a_Color.a);
    v_AlphaColour = record.u_AlphaColour;
    // u_TexPad holds the alpha-test selector in y (raw GL enum, 0 disabled) and the combine's displaced reference in z.
    v_Matte = vec4(record.u_TexPad.y, record.u_TexPad.z, 0.0, 0.0);
    v_FogColour = record.u_FogColor;
    v_FogParams = record.u_FogParams;
    v_FogDistance = (int(record.u_FogParams.w + 0.5) & 7) == 0 ? 0.0 : facetFogDistance(record, a_Position);
    gl_Position = record.u_ProjectionMatrix * vec4(a_Position, 1.0);
}
