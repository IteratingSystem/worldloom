#ifdef GL_ES
precision mediump float;
#endif
varying vec2 v_texCoords;
uniform sampler2D u_lightMap;
uniform sampler2D u_sceneColor;
uniform sampler2D u_groundShadow;
uniform sampler2D u_entityMask;
uniform sampler2D u_receiverShadow;
uniform float u_ambientScale;
uniform vec2 u_shadowTexel;
uniform vec2 u_shadowUvOffset;
uniform vec2 u_shadowTexelOrigin;

float softShadow(sampler2D textureSampler, vec2 uv) {
    // 以世界纹素坐标确定柔化方向，移动相机时同一世界位置的采样保持稳定。
    vec2 worldTexel = u_shadowTexelOrigin + uv / u_shadowTexel;
    float phase = dot(worldTexel / 8.0, vec2(0.067, 0.113));
    vec2 jitter = vec2(sin(phase), cos(phase)) * u_shadowTexel * 0.65;
    float center = texture2D(textureSampler, uv).r;
    float positive = texture2D(textureSampler, uv + jitter).r;
    float negative = texture2D(textureSampler, uv - jitter).r;
    return center * 0.5 + (positive + negative) * 0.25;
}

void main() {
    vec2 shadowUv = v_texCoords + u_shadowUvOffset;
    vec4 light = texture2D(u_lightMap, shadowUv);
    float rgbIntensity = max(light.r, max(light.g, light.b));
    if (rgbIntensity < 0.001) {
        gl_FragColor = vec4(0.0);
        return;
    }
    float entity = texture2D(u_entityMask, shadowUv).r;
    float ground = softShadow(u_groundShadow, shadowUv)
        * (1.0 - entity);
    float receiver = softShadow(u_receiverShadow, shadowUv);
    float visibility = 1.0 - max(ground, receiver);
    // box2dlights的RGB已经包含光源衰减；使用原场景颜色计算漫反射贡献。
    vec3 albedo = texture2D(u_sceneColor, v_texCoords).rgb;
    gl_FragColor = vec4(albedo * light.rgb * (visibility * u_ambientScale), 0.0);
}
