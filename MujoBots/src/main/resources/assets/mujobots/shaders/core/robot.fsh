#version 150
#moj_import <fog.glsl>
uniform sampler2D Sampler0;
uniform sampler2D Sampler3;
uniform vec4 BaseColor;
uniform float Metallic;
uniform float Smoothness;
uniform float HasTexture;
uniform float LightLevel;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
in vec3 viewPosition;
in vec3 viewNormal;
in vec2 texCoord;
out vec4 fragColor;
const float PI = 3.14159265359;
void main() {
    vec4 base = BaseColor;
    float metal = Metallic, gloss = Smoothness;
    if (HasTexture > 0.5) {
        base *= texture(Sampler0, texCoord);
        vec4 ms = texture(Sampler3, texCoord);
        metal *= ms.r;
        gloss *= ms.a;
    }
    vec3 albedo = pow(max(base.rgb, vec3(0.0)), vec3(2.2));
    vec3 N = normalize(viewNormal), V = normalize(-viewPosition);
    vec3 L = normalize(vec3(-0.3, 0.85, 0.6)), H = normalize(V + L);
    float nv = max(dot(N,V), 0.001), nl = max(dot(N,L), 0.0), nh = max(dot(N,H), 0.0);
    float rough = max(0.055, 1.0 - gloss);
    float a2 = rough*rough*rough*rough;
    float denominator = nh*nh*(a2-1.0)+1.0;
    float distribution = a2 / max(PI*denominator*denominator, 0.00001);
    float k = (rough+1.0)*(rough+1.0)/8.0;
    float geometry = nv/(nv*(1.0-k)+k) * nl/max(nl*(1.0-k)+k, 0.0001);
    vec3 f0 = mix(vec3(0.04), albedo, metal);
    vec3 fresnel = f0 + (1.0-f0)*pow(1.0-max(dot(H,V),0.0),5.0);
    vec3 specular = distribution*geometry*fresnel/max(4.0*nv*nl,0.0001);
    vec3 diffuse = (1.0-fresnel)*(1.0-metal)*albedo/PI;
    vec3 reflection = reflect(-V,N);
    vec3 sky = mix(vec3(0.12,0.15,0.19), vec3(0.62,0.70,0.82), reflection.y*0.5+0.5);
    vec3 ambient = albedo*(1.0-metal)*0.20 + sky*f0*(0.35+0.35*gloss);
    vec3 lit = (ambient + (diffuse+specular)*nl*2.2) * LightLevel;
    lit = lit / (lit + vec3(1.0));
    vec4 color = vec4(pow(lit,vec3(1.0/2.2)), base.a);
    fragColor = linear_fog(color, length(viewPosition), FogStart, FogEnd, FogColor);
}
