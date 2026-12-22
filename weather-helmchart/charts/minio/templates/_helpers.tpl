{{- define "minio.fullname" -}}
{{- printf "%s-minio" .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "minio.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{ include "minio.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{- define "minio.selectorLabels" -}}
app.kubernetes.io/name: minio
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "minio.accessKey" -}}
{{- if and .Values.global .Values.global.minio .Values.global.minio.accessKey -}}
{{- .Values.global.minio.accessKey -}}
{{- else -}}
{{- .Values.accessKey -}}
{{- end -}}
{{- end -}}

{{- define "minio.secretKey" -}}
{{- if and .Values.global .Values.global.minio .Values.global.minio.secretKey -}}
{{- .Values.global.minio.secretKey -}}
{{- else -}}
{{- .Values.secretKey -}}
{{- end -}}
{{- end -}}

{{- define "minio.apiPort" -}}
{{- if and .Values.global .Values.global.minio .Values.global.minio.apiPort -}}
{{- .Values.global.minio.apiPort -}}
{{- else -}}
{{- .Values.service.apiPort -}}
{{- end -}}
{{- end -}}

{{- define "minio.consolePort" -}}
{{- if and .Values.global .Values.global.minio .Values.global.minio.consolePort -}}
{{- .Values.global.minio.consolePort -}}
{{- else -}}
{{- .Values.service.consolePort -}}
{{- end -}}
{{- end -}}
