shader_type spatial;
render_mode blend_mix, cull_back, specular_schlick_ggx;

uniform vec3 deep : source_color = vec3(0.07, 0.22, 0.28);
uniform vec3 shallow : source_color = vec3(0.24, 0.42, 0.47);

void vertex() {
	float t = TIME;
	VERTEX.y += sin(VERTEX.x * 0.25 + t * 0.9) * 0.07 + cos(VERTEX.z * 0.2 + t * 1.2) * 0.07;
}

void fragment() {
	float fres = pow(1.0 - clamp(dot(NORMAL, VIEW), 0.0, 1.0), 4.0) * 0.7;
	float ripple = sin(UV.x * 300.0 + TIME * 1.5) * sin(UV.y * 260.0 - TIME * 1.1) * 0.04;
	ALBEDO = mix(deep, shallow, clamp(fres + ripple, 0.0, 1.0));
	ALPHA = 0.9;
	ROUGHNESS = 0.4;
	SPECULAR = 0.25;
}
