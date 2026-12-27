package ru.vkr.rca.app.api;

import org.springframework.web.bind.annotation.RestController;

import ru.vkr.rca.app.api.generated.AlertsApi;
import ru.vkr.rca.app.api.generated.model.AlertmanagerWebhook;
import ru.vkr.rca.app.api.generated.model.WebhookResult;
import ru.vkr.rca.app.application.AlertNotificationService;
import ru.vkr.rca.app.application.GroupNotification;

/** Приёмник webhook Alertmanager. */
@RestController
class AlertController implements AlertsApi {

    private final AlertNotificationService notifications;
    private final IncidentApiMapper mapper;
    private final JsonConversions json;

    AlertController(AlertNotificationService notifications, IncidentApiMapper mapper, JsonConversions json) {
        this.notifications = notifications;
        this.mapper = mapper;
        this.json = json;
    }

    @Override
    public WebhookResult receiveAlerts(AlertmanagerWebhook webhook) {
        boolean resolved = webhook.status() == AlertmanagerWebhook.StatusEnum.RESOLVED;
        return mapper.webhookResult(notifications.handle(
                new GroupNotification(webhook.groupKey(), resolved, mapper.alerts(webhook.alerts()), json.toJsonObject(webhook))));
    }
}
