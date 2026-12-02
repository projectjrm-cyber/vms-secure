CREATE INDEX visitors_office_tenure_mobile_time
    ON visitors (office_id, officer_tenure_id, mobile_number, check_in_time DESC);
