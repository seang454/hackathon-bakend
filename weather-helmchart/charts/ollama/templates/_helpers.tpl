{{- define "ollama.fullname" -}}
{{- printf "%s-ollama" .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "ollama.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{ include "ollama.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{- define "ollama.selectorLabels" -}}
app.kubernetes.io/name: ollama
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "ollama.port" -}}
{{- if and .Values.global .Values.global.ollama .Values.global.ollama.port -}}
{{- .Values.global.ollama.port -}}
{{- else -}}
{{- .Values.service.port -}}
{{- end -}}
{{- end -}}

{{- define "ollama.model" -}}
{{- if and .Values.global .Values.global.ollama .Values.global.ollama.model -}}
{{- .Values.global.ollama.model -}}
{{- else -}}
{{- .Values.model -}}
{{- end -}}
{{- end -}}
