{{- define "postgres.fullname" -}}
{{- printf "%s-postgres" .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "postgres.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{ include "postgres.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{- define "postgres.selectorLabels" -}}
app.kubernetes.io/name: postgres
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "postgres.database" -}}
{{- if and .Values.global .Values.global.postgres .Values.global.postgres.database -}}
{{- .Values.global.postgres.database -}}
{{- else -}}
{{- .Values.database -}}
{{- end -}}
{{- end -}}

{{- define "postgres.username" -}}
{{- if and .Values.global .Values.global.postgres .Values.global.postgres.username -}}
{{- .Values.global.postgres.username -}}
{{- else -}}
{{- .Values.username -}}
{{- end -}}
{{- end -}}

{{- define "postgres.password" -}}
{{- if and .Values.global .Values.global.postgres .Values.global.postgres.password -}}
{{- .Values.global.postgres.password -}}
{{- else -}}
{{- .Values.password -}}
{{- end -}}
{{- end -}}

{{- define "postgres.port" -}}
{{- if and .Values.global .Values.global.postgres .Values.global.postgres.port -}}
{{- .Values.global.postgres.port -}}
{{- else -}}
{{- .Values.service.port -}}
{{- end -}}
{{- end -}}
