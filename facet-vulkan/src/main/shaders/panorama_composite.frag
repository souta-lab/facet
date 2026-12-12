#version 450
// Native panorama composite (#1609 step 3): the blurred working image, drawn as
// the final quad into the composite target with alpha forced opaque - the menu
// background texture is opaque by construction (the #1178 dark-panorama seat was
// a presentation-side alpha defect, so the native path pins alpha to 1).
layout(set = 0, binding = 0) uniform sampler2D u_Src;
layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;
void main() {
    vec4 c = texture(u_Src, v_Uv);
    o_Color = vec4(c.rgb, 1.0);
}
