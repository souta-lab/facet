#version 450
#extension GL_EXT_nonuniform_qualifier : require

// Facet - the model instance fragment stage: immediate_tex_color_lit.frag with the texture taken from the shared
// array and the combine / alpha reference from the instance instead of the push block. The
// run push block carries independent fog, evaluated per vertex and applied after texturing/lighting/combine.

layout(push_constant) uniform RunConstants {
    mat4 projection;
    vec4 fogColor;
    vec4 fogParams;
} runState;

layout(set = 0, binding = 0) uniform sampler2D textures[];

layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 2) flat in int v_Texture;
layout(location = 3) flat in vec4 v_Combine;
layout(location = 4) flat in float v_AlphaRef;
layout(location = 5) in float v_FogFactor;
layout(location = 6) flat in int v_AlphaFunction;
layout(location = 0) out vec4 fragColor;

// Same comparison contract as the native immediate program, including an enabled reference of zero.
// Fast-paths GL_GREATER (0x0204) and disabled (0), which account for almost all Minecraft entity draws.
bool alphaPass(int function, float alpha, float reference) {
    if (function == 0x0204) return alpha > reference;
    if (function == 0) return true;
    if (function == 0x0206) return alpha >= reference;
    if (function == 0x0201) return alpha < reference;
    if (function == 0x0203) return alpha <= reference;
    if (function == 0x0202) return alpha == reference;
    if (function == 0x0205) return alpha != reference;
    if (function == 0x0200) return false;
    return true; // ALWAYS
}

void main() {
    vec4 colour = texture(textures[nonuniformEXT(v_Texture)], v_TexCoord) * v_Color;
    if (!alphaPass(v_AlphaFunction, colour.a, v_AlphaRef)) {
        discard;
    }
    if (v_Combine.w > 0.0) {
        colour.rgb = mix(colour.rgb, v_Combine.rgb, v_Combine.w);
    }
    if (v_FogFactor > 0.0) {
        colour.rgb = mix(colour.rgb, runState.fogColor.rgb, v_FogFactor);
    }
    colour.rgb=mix(colour.rgb,vec3(1.0,0.0,1.0),0.7); fragColor = colour; // instr1256
}
