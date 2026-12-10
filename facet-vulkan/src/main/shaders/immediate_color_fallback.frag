#version 450

// Facet - the narrow-device form of immediate_color.frag: the same fixed-function fog and alpha test, with
// the inputs arriving as the vertex stage's flat varyings rather than from a push block this device cannot
// host (its layouts declare up to 256 bytes; the guaranteed minimum is 128). The computation is unchanged:
// the alpha reference is the record's alpha/colour x, the fog colour and params are the record's own, exactly
// the bytes the push form's fragment stage read at offsets 112/128/144.

layout(location = 0) in vec4 v_Color;
layout(location = 1) in float v_FogDistance;
layout(location = 2) flat in vec4 v_AlphaColour;   // x alpha reference, yzw the current glColor's rgb
layout(location = 3) flat in vec4 v_FogColour;
layout(location = 4) flat in vec4 v_FogParams;
layout(location = 0) out vec4 fragColor;

/** How much fog this fragment gets: 0 for none, 1 for the fog colour entirely. Mode 0 is "fog off for this batch". */
float facetFogAmount(float distance) {
    int mode = int(v_FogParams.w + 0.5) & 7;
    if (mode == 0) {
        return 0.0;
    }
    float weight;
    if (mode == 1) {        // GL_EXP2: exp(-(density * d)^2), base e - the terrain block's sodium fog uses base 2 here
        float scaled = distance * v_FogParams.x;
        weight = clamp(exp(-(scaled * scaled)), 0.0, 1.0);
    } else if (mode == 2) { // GL_EXP: exp(-density * d)
        weight = clamp(exp(-(distance * v_FogParams.x)), 0.0, 1.0);
    } else {                // GL_LINEAR
        float span = max(v_FogParams.z - v_FogParams.y, 0.000001);
        weight = clamp((v_FogParams.z - distance) / span, 0.0, 1.0);
    }
    return (1.0 - weight) * v_FogColour.a;
}

void main() {
    vec4 colour = v_Color;
    if (v_AlphaColour.x > 0.0 && colour.a < v_AlphaColour.x) {
        discard;
    }
    colour.rgb = mix(colour.rgb, v_FogColour.rgb, facetFogAmount(v_FogDistance));
    colour.rgb = mix(colour.rgb, vec3(1.0,1.0,1.0), 0.7); fragColor = colour; // instr1256
}
