#version 450

#extension GL_EXT_nonuniform_qualifier : enable

// Facet - the bindless array form of immediate_block_records.frag: both the block texture and
// the lightmap are sampled from the shared BindlessDescriptorArray at set 0, binding 0.

layout(set = 0, binding = 0) uniform sampler2D u_Textures[];

layout(location = 0) in vec4 v_Color;
layout(location = 1) in vec2 v_TexCoord;
layout(location = 2) in vec2 v_Lightmap;
layout(location = 3) flat in float v_AlphaRef;
layout(location = 4) flat in int v_TextureIndex;
layout(location = 5) flat in int v_LightmapIndex;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 light = texture(u_Textures[nonuniformEXT(v_LightmapIndex)], v_Lightmap);
    vec4 tex = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord);
    vec4 colour = tex * v_Color * light;
    colour.a = tex.a * v_Color.a;
    if (v_AlphaRef > 0.0 && colour.a < v_AlphaRef) {
        discard;
    }
    colour.rgb = mix(colour.rgb, vec3(1.0,0.5,0.0), 0.7); fragColor = colour; // instr1256
}
