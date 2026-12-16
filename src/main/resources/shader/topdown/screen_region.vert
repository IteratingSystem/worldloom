attribute vec2 a_texCoord;
uniform vec4 u_drawBounds;
varying vec2 v_texCoords;

void main() {
    // 局部矩形仍使用完整缓冲的 UV，保持原采样坐标及纹素尺寸。
    v_texCoords = mix(u_drawBounds.xy, u_drawBounds.zw, a_texCoord);
    gl_Position = vec4(v_texCoords * 2.0 - 1.0, 0.0, 1.0);
}
