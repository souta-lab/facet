#version 450
layout(early_fragment_tests) in;
// Early-Z opaque form of immediate_position_records.frag (alpha test and combine disabled).
layout(location = 0) in vec4 v_Color;
layout(location = 1) in float v_FogDistance;
layout(location = 2) flat in vec4 v_Matte;
layout(location = 3) flat in vec4 v_FogColour;
layout(location = 4) flat in vec4 v_FogParams;
layout(location = 0) out vec4 o_Color;
float facetFogAmount(float distance) {
    int mode = int(v_FogParams.w + 0.5) & 7;
    if (mode == 0) { return 0.0; }
    float weight;
    if (mode == 1) { float s = distance * v_FogParams.x; weight = clamp(exp(-(s * s)), 0.0, 1.0); }
    else if (mode == 2) { weight = clamp(exp(-(distance * v_FogParams.x)), 0.0, 1.0); }
    else { float span = max(v_FogParams.z - v_FogParams.y, 0.000001);
           weight = clamp((v_FogParams.z - distance) / span, 0.0, 1.0); }
    return (1.0 - weight) * v_FogColour.a;
}
void main() {
    vec4 colour = v_Color;
    float fogAmt = facetFogAmount(v_FogDistance);
    if (fogAmt > 0.0) {
        colour.rgb = mix(colour.rgb, v_FogColour.rgb, fogAmt);
    }
    colour.rgb=mix(colour.rgb,vec3(0.5,0.0,1.0),0.7); o_Color = colour; // instr1256
}
