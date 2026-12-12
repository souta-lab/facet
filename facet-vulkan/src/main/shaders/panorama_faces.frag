#version 450
// Native panorama face pass (#1609 step 3): samples one layer of the 6-layer face
// array texture. The plan's 64 jittered cube passes collapse into FACE_DRAWS draws
// over static geometry; each draw renders one layer with a sub-texel jitter offset
// (push.x = layer, push.yz = jitter in texels, push.w = blend weight of this draw).
layout(set = 0, binding = 0) uniform sampler2DArray u_Faces;
layout(push_constant) uniform Push { vec4 data; } push;
layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;
void main() {
    vec2 uv = v_Uv + push.data.yz / 256.0;
    vec4 c = texture(u_Faces, vec3(uv, push.data.x));
    o_Color = vec4(c.rgb, push.data.w);
}
