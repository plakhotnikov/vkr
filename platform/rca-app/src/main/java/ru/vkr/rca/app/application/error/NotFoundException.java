package ru.vkr.rca.app.application.error;

public class NotFoundException extends RuntimeException {

    /** @param what вид объекта в родительном падеже: «инцидента», «запуска» */
    public NotFoundException(String what, Object id) {
        super("нет " + what + " " + id);
    }
}
