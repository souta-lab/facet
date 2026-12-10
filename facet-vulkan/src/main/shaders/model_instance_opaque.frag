#version 450
#extension GL_EXT_nonuniform_qualifier : require
layout(early_fragment_tests) in;

// Early-Z opaque form of model_instance.frag (alpha test disabled, no discard).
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

void main() {
    vec4 colour = texture(textures[nonuniformEXT(v_Texture)], v_TexCoord) * v_Color;
    if (v_Combine.w > 0.0) {
        colour.rgb = mix(colour.rgb, v_Combine.rgb, v_Combine.w);
    }
    if (v_FogFactor > 0.0) {
        colour.rgb = mix(colour.rgb, runState.fogColor.rgb, v_FogFactor);
    }
    colour.rgb=mix(colour.rgb,vec3(1.0,0.0,1.0),0.7); fragColor = colour; // instr1256
}
