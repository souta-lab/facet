// Fragment stage for immediate_combine4.vert: unit 0 MODULATE, or the three-unit light combine Xaero's World Map sets
// up in GuiMap.setupTextures (u_Combine = 1).
#version 450

// Facet - immediate-mode POSITION_TEX geometry, fragment stage (the water surface, the sun and the moon, the clouds).
//
// The fixed-function fog is applied here, after the alpha test and the combine, exactly where OpenGL applies it: the
// fog coordinate arrives interpolated from the vertex stage and the mode decides the fragment's weight. GL's own
// formulas, not approximations of them:
//   LINEAR  f = (end - d) / (end - start), clamped to 0..1
//   EXP     f = exp(-density * d)
//   EXP2    f = exp(-(density * d)^2)
// f is the fragment's own weight; the blended colour is mix(fragment, fogColour, 1 - f). The fragment's alpha is not
// touched, which is also what the fixed pipeline does.

layout(set = 0, binding = 0) uniform sampler2D u_Texture;


layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in float v_FogDistance;
layout(location = 3) in vec2 v_TexCoord2;
layout(location = 4) in vec2 v_TexCoord3;
layout(location = 0) out vec4 fragColor;

// The alpha test, at offset 112 of the push-constant block: Minecraft runs it through glAlphaFunc and cutout content
// depends on the discard. A threshold of exactly 0 leaves every fragment in, which is what a batch drawn with the
// test disabled gets.
layout(push_constant) uniform PushConstants {
    mat4 u_ProjectionMatrix;
    // The model view is affine, so only its three rotation/translation columns are passed and the shader rebuilds the
    // fourth. With the alpha reference at 112 the whole block was 116 bytes - inside the 128 Vulkan guarantees (S19) -
    // and it is declared identically in both stages, which is what the driver requires. The fog block appended after it
    // takes the block to 208, the size the lit ITEM pipeline already required of the device.
    vec4 u_MvColumn0;   // 64, dead
    layout(offset = 92) float u_Combine; // 0: unit 0 MODULATE only; 1: the three-unit light combine
    // 96: the current colour's alpha, already in v_Color.a from the vertex stage. Declared so both stages describe the
    // same block; this stage reads the interpolated value, not the slot.
    layout(offset = 96) float u_ColorA;
    // 104: the alpha reference a combine marker at 112 displaced (the writer puts it here whenever it writes a
    // negative reference at 112; 0 for a non-combine group).
    layout(offset = 104) float u_CombineAlphaRef;
    layout(offset = 112) float u_AlphaRef;
    layout(offset = 116) float u_ColorR;
    layout(offset = 120) float u_ColorG;
    layout(offset = 124) float u_ColorB;

    // ---- fixed-function fog, appended after the original 128 bytes (declared identically in the vertex stage) ----
    layout(offset = 128) vec4 u_FogColor;   // rgb = GL_FOG_COLOR, a = blend weight (1.0 in vanilla)
    layout(offset = 144) vec4 u_FogParams;  // x density, y start, z end, w = mode + 8 * shape
    layout(offset = 160) vec4 u_FogRow0;
    layout(offset = 176) vec4 u_FogRow1;
    layout(offset = 192) vec4 u_FogRow2;
} facet;

/** How much fog this fragment gets: 0 for none, 1 for the fog colour entirely. Mode 0 is "fog off for this batch". */
float facetFogAmount(float distance) {
    int mode = int(facet.u_FogParams.w + 0.5) & 7;
    if (mode == 0) {
        return 0.0;
    }
    float weight;
    if (mode == 1) {        // GL_EXP2: exp(-(density * d)^2), base e - the terrain block's sodium fog uses base 2 here
        float scaled = distance * facet.u_FogParams.x;
        weight = clamp(exp(-(scaled * scaled)), 0.0, 1.0);
    } else if (mode == 2) { // GL_EXP: exp(-density * d)
        weight = clamp(exp(-(distance * facet.u_FogParams.x)), 0.0, 1.0);
    } else {                // GL_LINEAR
        float span = max(facet.u_FogParams.z - facet.u_FogParams.y, 0.000001);
        weight = clamp((facet.u_FogParams.z - distance) / span, 0.0, 1.0);
    }
    return (1.0 - weight) * facet.u_FogColor.a;
}

void main() {
    vec4 colour;
    if (facet.u_Combine > 0.5) {
        // The three units' fixed-function environments, each clamped as GL clamps a combiner's output:
        //   unit 0 COMBINE: rgb = SUBTRACT(primary.rgb, texture.a), alpha = REPLACE(primary.a)
        //   unit 2 COMBINE: rgb = ADD(previous.rgb, texture.a),      alpha = REPLACE(primary.a)
        //   unit 3 MODULATE: previous * texture
        vec4 t0 = texture(u_Texture, v_TexCoord);
        vec4 t2 = texture(u_Texture, v_TexCoord2);
        vec4 t3 = texture(u_Texture, v_TexCoord3);
        vec3 rgb = clamp(v_Color.rgb - vec3(t0.a), 0.0, 1.0);
        rgb = clamp(rgb + vec3(t2.a), 0.0, 1.0);
        colour = vec4(rgb * t3.rgb, v_Color.a * t3.a);
    } else {
        colour = texture(u_Texture, v_TexCoord) * v_Color;
    }
    if (facet.u_AlphaRef < 0.0) {
        // The alpha test still applies under the combine (GREATER, on the alpha computed above): the reference the
        // combine displaced from 112 travels at 104. The same branch in immediate_tex_color.frag.
        if (facet.u_CombineAlphaRef > 0.0 && colour.a <= facet.u_CombineAlphaRef) {
            discard;
        }
        // The GL_COMBINE interpolate the fixed pipeline applied for the hurt flash and the team outline: the constant
        // sits in the colour slots and its alpha is the mix factor. Alpha comes through unchanged - the combine setup
        // leaves it on unit 0's result.
        colour.rgb = mix(colour.rgb, vec3(facet.u_ColorR, facet.u_ColorG, facet.u_ColorB), -facet.u_AlphaRef);
    } else if (facet.u_AlphaRef > 0.0 && colour.a < facet.u_AlphaRef) {
        discard;
    }
    colour.rgb = mix(colour.rgb, facet.u_FogColor.rgb, facetFogAmount(v_FogDistance));
    colour.rgb = mix(colour.rgb, vec3(0.0,1.0,1.0), 0.7); fragColor = colour; // instr1256
}
