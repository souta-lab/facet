#version 450
// Native panorama blur pass (#1609 step 3): one rotate-and-blur iteration of the
// vanilla algorithm as a 3x3 tent filter over the copied working image.
// push.x = iteration (0-based), push.y = texel size of the working image.
layout(set = 0, binding = 0) uniform sampler2D u_Src;
layout(push_constant) uniform Push { vec4 data; } push;
layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;
void main() {
    float t = push.data.y;
    vec4 sum = texture(u_Src, v_Uv) * 4.0;
    sum += texture(u_Src, v_Uv + vec2( t, 0.0)) * 2.0;
    sum += texture(u_Src, v_Uv + vec2(-t, 0.0)) * 2.0;
    sum += texture(u_Src, v_Uv + vec2(0.0,  t)) * 2.0;
    sum += texture(u_Src, v_Uv + vec2(0.0, -t)) * 2.0;
    sum += texture(u_Src, v_Uv + vec2( t,  t));
    sum += texture(u_Src, v_Uv + vec2(-t,  t));
    sum += texture(u_Src, v_Uv + vec2( t, -t));
    sum += texture(u_Src, v_Uv + vec2(-t, -t));
    o_Color = sum / 16.0;
}
