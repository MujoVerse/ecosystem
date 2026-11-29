#version 150
in vec3 Position;
in vec4 Color;
in vec2 UV0;
in vec3 Normal;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
out vec3 viewPosition;
out vec3 viewNormal;
out vec2 texCoord;
void main() {
    vec4 p = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * p;
    viewPosition = p.xyz;
    viewNormal = normalize(mat3(ModelViewMat) * Normal);
    texCoord = UV0;
}
