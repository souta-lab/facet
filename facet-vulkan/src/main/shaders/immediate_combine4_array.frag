#version 450

#extension GL_EXT_nonuniform_qualifier : enable

// Facet - the bindless-array form of immediate_combine4_records.frag.
layout(set = 0, binding = 0) uniform sampler2D u_Textures[];

layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in float v_FogDistance;
layout(location = 3) in vec2 v_TexCoord2;
layout(location = 4) in vec2 v_TexCoord3;
layout(location = 5) flat in vec4 v_AlphaColour;
layout(location = 6) flat in float v_Combine;
layout(location = 7) flat in vec4 v_FogColour;
layout(location = 8) flat in vec4 v_FogParams;
layout(location = 9) flat in int v_TextureIndex;
layout(location = 10) flat in float v_CombineAlphaRef;
layout(location = 0) out vec4 fragColor;

float facetFogAmount(float distance) {
    int mode = int(v_FogParams.w + 0.5) & 7;
    if (mode == 0) {
        return 0.0;
    }
    float weight;
    if (mode == 1) {        // GL_EXP2
        float scaled = distance * v_FogParams.x;
        weight = clamp(exp(-(scaled * scaled)), 0.0, 1.0);
    } else if (mode == 2) { // GL_EXP
        weight = clamp(exp(-(distance * v_FogParams.x)), 0.0, 1.0);
    } else {                // GL_LINEAR
        float span = max(v_FogParams.z - v_FogParams.y, 0.000001);
        weight = clamp((v_FogParams.z - distance) / span, 0.0, 1.0);
    }
    return (1.0 - weight) * v_FogColour.a;
}

void main() {
    vec4 colour;
    if (v_Combine > 0.5) {
        vec4 t0 = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord);
        vec4 t2 = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord2);
        vec4 t3 = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord3);
        vec3 rgb = clamp(v_Color.rgb - vec3(t0.a), 0.0, 1.0);
        rgb = clamp(rgb + vec3(t2.a), 0.0, 1.0);
        colour = vec4(rgb * t3.rgb, v_Color.a * t3.a);
    } else {
        colour = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord) * v_Color;
    }
    if (v_AlphaColour.x < 0.0) {
        // The alpha test still applies under the combine (GREATER), on the reference displaced to
        // v_CombineAlphaRef - the same branch as immediate_combine4_records.frag.
        if (v_CombineAlphaRef > 0.0 && colour.a <= v_CombineAlphaRef) {
            discard;
        }
        colour.rgb = mix(colour.rgb, v_AlphaColour.yzw, -v_AlphaColour.x);
    } else if (v_AlphaColour.x > 0.0 && colour.a < v_AlphaColour.x) {
        discard;
    }
    colour.rgb = mix(colour.rgb, v_FogColour.rgb, facetFogAmount(v_FogDistance));
    colour.rgb = mix(colour.rgb, vec3(0.0,1.0,1.0), 0.7); fragColor = colour; // instr1256
}
