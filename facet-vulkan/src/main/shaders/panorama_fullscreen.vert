#version 450
// Fullscreen quad for the native panorama passes (#1609 step 3): no vertex input,
// positions come from gl_VertexIndex alone (4-vertex triangle strip, the shape
// FullscreenPassPipeline.draw records). UV origin is the picture's top-left row.
layout(location = 0) out vec2 v_Uv;
void main() {
    vec2 p = vec2(float(gl_VertexIndex & 1), float((gl_VertexIndex >> 1) & 1));
    v_Uv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
